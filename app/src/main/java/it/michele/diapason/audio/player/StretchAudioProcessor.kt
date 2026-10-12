package it.michele.diapason.audio.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.EMPTY_BUFFER
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * ExoPlayer audio processor that changes speed and pitch independently, using Rubber Band.
 *
 * Speed and pitch can change while playing, without flushing the player: this keeps the sound
 * continuous. At exactly 100% speed and 0 transposition the audio passes through untouched.
 *
 * ExoPlayer itself always thinks it plays at speed 1.0. To keep the reported position correct,
 * this class keeps a map from "output frames played" to "input (song) frames" — see [mediaDurationUs].
 *
 * Settings are written from the UI thread; everything else runs on the playback thread.
 */
@OptIn(UnstableApi::class)
class StretchAudioProcessor : AudioProcessor {

    /** Playback speed: 0.5 = half speed. */
    @Volatile var speed: Double = 1.0

    /** Pitch factor: 2.0 = one octave up. */
    @Volatile var pitchScale: Double = 1.0

    /** Keep the voice timbre when transposing. */
    @Volatile var formantPreserved: Boolean = false

    /** R3 "finer" engine (best quality) instead of R2 "faster" engine (less battery). */
    @Volatile var highQuality: Boolean = true

    private var pendingFormat = AudioFormat.NOT_SET
    private var format = AudioFormat.NOT_SET

    private var handle = 0L
    private var handleRate = 0
    private var handleChannels = 0
    private var handleFiner = true

    private var stretching = false
    private var appliedSpeed = 1.0
    private var appliedPitch = 1.0
    private var appliedFormant = false

    private var inputEnded = false
    private var stretcherFinished = false
    private var emptyAfterFinal = 0

    private var stage: ByteBuffer = EMPTY_BUFFER
    private var pendingOutput: ByteBuffer = EMPTY_BUFFER
    private var scratchInput: ByteBuffer = EMPTY_BUFFER

    private var inputFrames = 0L
    private var outputFrames = 0L

    // Rubber Band keeps "ringing" after its last input; we stop exactly at the expected length.
    private var expectedStretchOutput = 0.0
    private var stretchOutput = 0L
    private val positionMap = PositionMap()

    override fun configure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw UnhandledAudioFormatException(inputAudioFormat)
        }
        pendingFormat = inputAudioFormat
        return inputAudioFormat
    }

    override fun isActive(): Boolean = pendingFormat != AudioFormat.NOT_SET

    override fun flush(streamMetadata: AudioProcessor.StreamMetadata) {
        format = pendingFormat
        pendingOutput = EMPTY_BUFFER
        inputEnded = false
        stretcherFinished = false
        emptyAfterFinal = 0
        inputFrames = 0
        outputFrames = 0
        if (format == AudioFormat.NOT_SET) return

        appliedSpeed = speed
        appliedPitch = pitchScale
        appliedFormant = formantPreserved
        stretching = needsStretch(appliedSpeed, appliedPitch)
        positionMap.reset(if (stretching) appliedSpeed else 1.0)
        if (stretching) startStretcher()
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val bytesPerFrame = format.bytesPerFrame
        stage.clear()
        applyLiveSettings()

        if (stretching) {
            val frames = min(inputBuffer.remaining() / bytesPerFrame, CHUNK_FRAMES)
            if (frames > 0) feedStretcher(inputBuffer, frames)
            drainStretcher(untilFinished = false)
        } else {
            val frames = inputBuffer.remaining() / bytesPerFrame
            if (frames > 0) {
                val bytes = frames * bytesPerFrame
                ensureStageCapacity(bytes)
                val oldLimit = inputBuffer.limit()
                inputBuffer.limit(inputBuffer.position() + bytes)
                stage.put(inputBuffer)
                inputBuffer.limit(oldLimit)
                inputFrames += frames
                outputFrames += frames
            }
        }
        stage.flip()
        pendingOutput = stage
    }

    override fun queueEndOfStream() {
        inputEnded = true
        if (stretching) RubberBandNative.process(handle, null, 0, 0, true)
    }

    override fun getOutput(): ByteBuffer {
        if (!pendingOutput.hasRemaining() && inputEnded && stretching && !stretcherFinished) {
            stage.clear()
            drainStretcher(untilFinished = false)
            stage.flip()
            pendingOutput = stage
        }
        val out = pendingOutput
        pendingOutput = EMPTY_BUFFER
        return out
    }

    override fun isEnded(): Boolean =
        inputEnded && !pendingOutput.hasRemaining() && (!stretching || stretcherFinished)

    override fun reset() {
        flush(AudioProcessor.StreamMetadata.DEFAULT)
        releaseStretcher()
        pendingFormat = AudioFormat.NOT_SET
        format = AudioFormat.NOT_SET
        stage = EMPTY_BUFFER
        scratchInput = EMPTY_BUFFER
    }

    /** Converts time played on the speaker into time elapsed in the song. */
    fun mediaDurationUs(playoutDurationUs: Long): Long {
        val rate = format.sampleRate
        if (rate <= 0) return playoutDurationUs
        val outFrames = playoutDurationUs * rate / 1_000_000.0
        val inFrames = positionMap.inputAt(outFrames)
        return (inFrames * 1_000_000.0 / rate).toLong().coerceAtLeast(0)
    }

    // --- internals ---

    private fun needsStretch(speed: Double, pitch: Double) =
        abs(speed - 1.0) > 1e-4 || abs(pitch - 1.0) > 1e-5

    private fun startStretcher() {
        stretcherFinished = false
        emptyAfterFinal = 0
        expectedStretchOutput = 0.0
        stretchOutput = 0
        val finer = highQuality
        if (handle == 0L || handleRate != format.sampleRate ||
            handleChannels != format.channelCount || handleFiner != finer
        ) {
            releaseStretcher()
            handle = RubberBandNative.create(
                format.sampleRate, format.channelCount, finer, appliedFormant,
                1.0 / appliedSpeed, appliedPitch,
            )
            handleRate = format.sampleRate
            handleChannels = format.channelCount
            handleFiner = finer
        } else {
            RubberBandNative.reset(handle, 1.0 / appliedSpeed, appliedPitch)
        }
        RubberBandNative.setFormantPreserved(handle, appliedFormant)
    }

    private fun releaseStretcher() {
        if (handle != 0L) RubberBandNative.destroy(handle)
        handle = 0L
    }

    /** Applies speed/pitch changes made by the user since the last call. */
    private fun applyLiveSettings() {
        if (inputEnded) return
        val newSpeed = speed
        val newPitch = pitchScale
        val newFormant = formantPreserved
        val want = needsStretch(newSpeed, newPitch)

        when {
            want && !stretching -> {
                appliedSpeed = newSpeed
                appliedPitch = newPitch
                appliedFormant = newFormant
                startStretcher()
                stretching = true
                // Rubber Band output is time-aligned with its input, so the knee is exact.
                positionMap.anchor(outputFrames.toDouble(), inputFrames.toDouble(), newSpeed)
            }

            !want && stretching -> {
                // Let the stretcher play out what it still holds, then pass audio through.
                RubberBandNative.process(handle, null, 0, 0, true)
                drainStretcher(untilFinished = true)
                stretching = false
                appliedSpeed = 1.0
                appliedPitch = 1.0
                positionMap.anchor(outputFrames.toDouble(), inputFrames.toDouble(), 1.0)
            }

            stretching -> {
                if (newSpeed != appliedSpeed) {
                    RubberBandNative.setTimeRatio(handle, 1.0 / newSpeed)
                    // Audio already inside the stretcher still comes out at the old speed.
                    val knee = outputFrames + RubberBandNative.startDelay(handle).toDouble()
                    positionMap.changeSpeed(knee, newSpeed)
                    appliedSpeed = newSpeed
                }
                if (newPitch != appliedPitch) {
                    RubberBandNative.setPitchScale(handle, newPitch)
                    appliedPitch = newPitch
                }
                if (newFormant != appliedFormant) {
                    RubberBandNative.setFormantPreserved(handle, newFormant)
                    appliedFormant = newFormant
                }
            }
        }
    }

    private fun feedStretcher(input: ByteBuffer, frames: Int) {
        val bytes = frames * format.bytesPerFrame
        if (input.isDirect) {
            RubberBandNative.process(handle, input, input.position(), frames, false)
        } else {
            if (scratchInput.capacity() < bytes) {
                scratchInput = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
            }
            scratchInput.clear()
            val oldLimit = input.limit()
            input.limit(input.position() + bytes)
            scratchInput.put(input.duplicate())
            input.limit(oldLimit)
            RubberBandNative.process(handle, scratchInput, 0, frames, false)
        }
        input.position(input.position() + bytes)
        inputFrames += frames
        expectedStretchOutput += frames / appliedSpeed
    }

    /** Moves stretcher output into [stage]. */
    private fun drainStretcher(untilFinished: Boolean) {
        val bytesPerFrame = format.bytesPerFrame
        val finalising = untilFinished || inputEnded
        while (true) {
            val available = RubberBandNative.available(handle)
            if (available < 0) {
                stretcherFinished = true
                return
            }
            if (available == 0) {
                // After the final block the stretcher should report -1; guard against stalls.
                if (finalising && ++emptyAfterFinal > 3) stretcherFinished = true
                return
            }
            emptyAfterFinal = 0
            var wanted = available
            if (finalising) {
                val remaining = expectedStretchOutput.roundToLong() - stretchOutput
                if (remaining <= 0) {
                    stretcherFinished = true
                    return
                }
                wanted = min(wanted.toLong(), remaining).toInt()
            }
            ensureStageCapacity(wanted * bytesPerFrame)
            val got = RubberBandNative.retrieve(handle, stage, stage.position(), wanted)
            stage.position(stage.position() + got * bytesPerFrame)
            outputFrames += got
            stretchOutput += got
            if (got == 0 || !finalising) return
        }
    }

    private fun ensureStageCapacity(extraBytes: Int) {
        val needed = stage.position() + extraBytes
        if (stage.capacity() >= needed) return
        val bigger = ByteBuffer.allocateDirect(maxOf(needed, stage.capacity() * 2, 64 * 1024))
            .order(ByteOrder.nativeOrder())
        stage.flip()
        bigger.put(stage)
        stage = bigger
    }

    private companion object {
        /** Input frames handed to the stretcher per call: keeps each step short and smooth. */
        const val CHUNK_FRAMES = 4096
    }
}

/**
 * Piecewise-linear map from output frames (what the speaker played) to input frames (song
 * position). Each segment starts at an output frame and advances the input by `speed` per frame.
 */
internal class PositionMap {
    private class Segment(val outStart: Double, val inStart: Double, val speed: Double)

    private val segments = ArrayList<Segment>()

    @Synchronized
    fun reset(speed: Double) {
        segments.clear()
        segments.add(Segment(0.0, 0.0, speed))
    }

    /** Speed changes at [outFrame]; the input position stays continuous. */
    @Synchronized
    fun changeSpeed(outFrame: Double, speed: Double) {
        val start = maxOf(outFrame, segments.last().outStart)
        segments.add(Segment(start, inputAtLocked(start), speed))
        prune(start)
    }

    /** Pins output frame [outFrame] to input frame [inFrame] exactly (re-synchronises the map). */
    @Synchronized
    fun anchor(outFrame: Double, inFrame: Double, speed: Double) {
        while (segments.size > 1 && segments.last().outStart >= outFrame) segments.removeAt(segments.lastIndex)
        if (segments.size == 1 && segments[0].outStart >= outFrame) segments.clear()
        segments.add(Segment(outFrame, inFrame, speed))
        prune(outFrame)
    }

    @Synchronized
    fun inputAt(outFrame: Double): Double = inputAtLocked(outFrame)

    private fun inputAtLocked(outFrame: Double): Double {
        if (segments.isEmpty()) return outFrame
        var seg = segments[0]
        for (s in segments) {
            if (s.outStart <= outFrame) seg = s else break
        }
        return seg.inStart + (outFrame - seg.outStart) * seg.speed
    }

    /** Old segments are never asked for again (the speaker is at most a second behind). */
    private fun prune(latestOut: Double) {
        while (segments.size > 2 && segments[1].outStart < latestOut - PRUNE_FRAMES) {
            segments.removeAt(0)
        }
    }

    private companion object {
        const val PRUNE_FRAMES = 48_000.0 * 30
    }
}
