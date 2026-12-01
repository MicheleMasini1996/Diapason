package it.michele.diapason.audio.player

import android.util.Log
import it.michele.diapason.audio.decodeAudio
import it.michele.diapason.library.Take
import it.michele.diapason.library.pitchScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Prepares a take for [VoiceMixAudioProcessor]: mono, in song time and at a level that stands
 * up to the song ([TakeLevel]). A take sung with the song slowed down or transposed is brought
 * back to the original speed and key, so it can then follow any speed or key like the original voice.
 */
object TakeVoiceLoader {

    /**
     * [songRate] is the rate of the song in the player, or null when it is not known yet: then
     * the take's own rate is used, and the mixer converts (see [VoiceMixAudioProcessor]).
     */
    suspend fun load(take: Take, file: File, songRate: Int?): TakeVoice = withContext(Dispatchers.Default) {
        var rate = 0
        var mono: FloatBuilder? = null
        decodeAudio(file) { samples, frames, channels, sampleRate ->
            rate = sampleRate
            // Sized from the take's length: a whole-song take (several minutes) does not grow
            // and get copied as it is read, which needed about three times its memory.
            val m = mono ?: FloatBuilder(((take.durationMs + 1_000) * sampleRate / 1000).toInt()).also { mono = it }
            for (f in 0 until frames) {
                var sum = 0f
                for (c in 0 until channels) sum += samples[f * channels + c]
                m.add(sum / channels)
            }
        }
        var data = mono ?: FloatBuilder(0)
        val pitch = pitchScale(take.semitones, take.cents)
        if (take.speed != 1.0 || pitch != 1.0) data = toSongTime(data.toArray(), rate, take.speed, 1.0 / pitch)
        // Recorded raw, a take is often far quieter than the song: bring it up (the file stays as it is).
        val level = TakeLevel.measure(data.array, rate, data.size)
        Log.i(TAG, "Take ${take.id}: singing ${level.singingDb.roundToInt()} dB, peaks ${level.peakDb.roundToInt()} dB, played +${level.gainDb.roundToInt()} dB")
        val gain = level.gain
        val floats = data.array
        val shorts = ShortArray(data.size) { (TakeLevel.limit(floats[it] * gain) * 32767f).roundToInt().coerceIn(-32768, 32767).toShort() }
        placed(take, TakeVoice(take.id, shorts, rate, songRate ?: rate, 0))
    }

    private const val TAG = "TakeLevel"

    /** The same samples, placed and trimmed as [take] says now (after a sync nudge or a new trim). */
    fun placed(take: Take, voice: TakeVoice): TakeVoice {
        // Converted samples run at song speed: take time t is sample t × speed × rate.
        fun index(ms: Long) = (ms / 1000.0 * take.speed * voice.takeRate).roundToInt().coerceIn(0, voice.samples.size)
        return TakeVoice(
            takeId = take.id,
            samples = voice.samples,
            takeRate = voice.takeRate,
            songRate = voice.songRate,
            startFrame = startFrame(take, voice.songRate),
            from = index(take.trimStartMs),
            to = if (take.trimEndMs > 0) index(take.trimEndMs) else voice.samples.size,
            gaps = take.cuts.flatMap { listOf(index(it.startMs), index(it.endMs)) }.toIntArray(),
        )
    }

    /**
     * Song frame where the (converted) take begins. The take file starts [Take.syncOffsetMs]
     * before the song moment it was recorded on (time for the song to start and be heard).
     */
    fun startFrame(take: Take, songRate: Int): Long =
        ((take.songPositionMs - take.syncOffsetMs * take.speed) * songRate / 1000).roundToLong()

    /** Changes the length by [timeRatio] and the pitch by [pitchScale], with Rubber Band. */
    private fun toSongTime(input: FloatArray, rate: Int, timeRatio: Double, pitchScale: Double): FloatBuilder {
        val handle = RubberBandNative.create(rate, 1, true, true, timeRatio, pitchScale)
        val out = FloatBuilder((input.size * timeRatio).toInt() + 4096)
        val chunk = 4096
        val inBuffer = ByteBuffer.allocateDirect(chunk * 2).order(ByteOrder.nativeOrder())
        val outBuffer = ByteBuffer.allocateDirect(chunk * 2).order(ByteOrder.nativeOrder())
        fun drain() {
            while (true) {
                val available = RubberBandNative.available(handle)
                if (available <= 0) return
                outBuffer.clear()
                val got = RubberBandNative.retrieve(handle, outBuffer, 0, minOf(available, chunk))
                for (k in 0 until got) out.add(outBuffer.getShort(k * 2) / 32768f)
            }
        }
        try {
            var i = 0
            while (i < input.size) {
                val n = minOf(chunk, input.size - i)
                inBuffer.clear()
                for (k in 0 until n) inBuffer.putShort(k * 2, (input[i + k] * 32767f).roundToInt().coerceIn(-32768, 32767).toShort())
                RubberBandNative.process(handle, inBuffer, 0, n, false)
                drain()
                i += n
            }
            RubberBandNative.process(handle, null, 0, 0, true)
            drain()
        } finally {
            RubberBandNative.destroy(handle)
        }
        return out
    }
}

/** A growing list of floats without boxing, starting with room for [capacity]. */
private class FloatBuilder(capacity: Int) {
    /** The floats so far, in the first [size] places (the rest is spare room). */
    var array = FloatArray(capacity.coerceAtLeast(1 shl 12))
        private set
    var size = 0
        private set

    fun add(v: Float) {
        // A quarter more when the estimate was short: doubling a whole song needs too much memory.
        if (size == array.size) array = array.copyOf(size + size / 4 + 4096)
        array[size++] = v
    }

    fun toArray(): FloatArray = array.copyOf(size)
}
