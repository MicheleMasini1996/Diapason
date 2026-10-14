package it.michele.diapason.audio.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

/**
 * The song's mixer, before speed and pitch are changed:
 * - a separated song (4 channels: base L/R, voice L/R) comes out as stereo with the user's
 *   volumes for base and original voice;
 * - a [take] (the user singing) can be added on top, lined up with the song through [clock].
 *
 * Because it works in song time, the take then follows speed, transposition and loops exactly
 * like the original voice. Changes are heard almost at once, without interrupting playback.
 */
@OptIn(UnstableApi::class)
class VoiceMixAudioProcessor(private val clock: StreamClock) : BaseAudioProcessor() {

    /** Volume of the separated (original) voice. */
    @Volatile var voiceGain: Float = 1f
    /** Volume of the base, or of the whole song when it is not separated. */
    @Volatile var baseGain: Float = 1f
    /** A take to mix in, already in song time; null for none. */
    @Volatile var take: TakeVoice? = null
    @Volatile var takeGain: Float = 1f

    /** Song frame of the next input sample; -1 until known after a flush. */
    private var nextFrame = -1L

    /** Song frame where the audio restarted after the last seek (for tests). */
    @Volatile var lastStartFrame = -1L
        private set

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) return AudioFormat.NOT_SET
        return when (inputAudioFormat.channelCount) {
            4 -> AudioFormat(inputAudioFormat.sampleRate, 2, C.ENCODING_PCM_16BIT)
            1, 2 -> inputAudioFormat
            else -> AudioFormat.NOT_SET
        }
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        nextFrame = -1
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        // The format in use (a new one only takes effect at the next flush).
        val sampleRate = inputAudioFormat.sampleRate
        val channels = inputAudioFormat.channelCount
        val stems = channels == 4
        if (nextFrame < 0) {
            // Rounded: times are whole microseconds, a sample is about 23 of them.
            nextFrame = (clock.bufferStartUs * sampleRate + 500_000) / 1_000_000
            lastStartFrame = nextFrame
        }
        val frames = inputBuffer.remaining() / (channels * 2)
        val outChannels = if (stems) 2 else channels
        val out = replaceOutputBuffer(frames * outChannels * 2)
        val v = voiceGain
        val b = baseGain
        val t = take?.takeIf { it.songRate == sampleRate }
        val tg = takeGain
        var p = inputBuffer.position()
        for (i in 0 until frames) {
            val sung = if (t != null) t.sampleAt(nextFrame + i) * tg else 0f
            if (stems) {
                out.putShort(clamp(inputBuffer.getShort(p) * b + inputBuffer.getShort(p + 4) * v + sung))
                out.putShort(clamp(inputBuffer.getShort(p + 2) * b + inputBuffer.getShort(p + 6) * v + sung))
            } else {
                for (c in 0 until channels) out.putShort(clamp(inputBuffer.getShort(p + c * 2) * b + sung))
            }
            p += channels * 2
        }
        nextFrame += frames
        inputBuffer.position(inputBuffer.limit())
        out.flip()
    }

    override fun onReset() {
        nextFrame = -1
    }

    private fun clamp(x: Float): Short = x.toInt().coerceIn(-32768, 32767).toShort()
}

/**
 * A take ready to be mixed: mono 16-bit [samples] at the take's own rate ([takeRate]), in song
 * time (original speed and key), beginning at song frame [startFrame] of a song at [songRate].
 * Only samples [from] until [to] are heard (the take's trim), except the [gaps] (pieces cut in
 * the middle: start, end, start, end… in samples). The rate difference (a phone records at
 * 48 kHz, a song is often 44.1 kHz) is bridged while mixing, by interpolation.
 */
class TakeVoice(
    val takeId: String,
    val samples: ShortArray,
    val takeRate: Int,
    val songRate: Int,
    val startFrame: Long,
    val from: Int = 0,
    val to: Int = samples.size,
    val gaps: IntArray = IntArray(0),
) {
    private val step = takeRate.toDouble() / songRate

    fun sampleAt(songFrame: Long): Float {
        val pos = (songFrame - startFrame) * step
        if (pos < from || pos >= to - 1) return 0f
        var g = 0
        while (g < gaps.size) {
            if (pos >= gaps[g] && pos < gaps[g + 1]) return 0f
            g += 2
        }
        val i = pos.toInt()
        val frac = (pos - i).toFloat()
        return samples[i] + (samples[i + 1] - samples[i]) * frac
    }
}
