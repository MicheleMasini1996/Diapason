package it.michele.diapason.audio.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

/**
 * Mixes a separated song (4 channels: base L/R, voice L/R) down to stereo with the user's
 * volumes. Changes are heard almost at once, without interrupting playback. Inactive for
 * normal (stereo/mono) files.
 */
@OptIn(UnstableApi::class)
class StemMixAudioProcessor : BaseAudioProcessor() {

    @Volatile var voiceGain: Float = 1f
    @Volatile var baseGain: Float = 1f

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.channelCount != 4 || inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            return AudioFormat.NOT_SET
        }
        return AudioFormat(inputAudioFormat.sampleRate, 2, C.ENCODING_PCM_16BIT)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val frames = inputBuffer.remaining() / 8
        val out = replaceOutputBuffer(frames * 4)
        val v = voiceGain
        val b = baseGain
        var p = inputBuffer.position()
        repeat(frames) {
            val baseL = inputBuffer.getShort(p)
            val baseR = inputBuffer.getShort(p + 2)
            val voiceL = inputBuffer.getShort(p + 4)
            val voiceR = inputBuffer.getShort(p + 6)
            out.putShort(clamp(baseL * b + voiceL * v))
            out.putShort(clamp(baseR * b + voiceR * v))
            p += 8
        }
        inputBuffer.position(inputBuffer.limit())
        out.flip()
    }

    private fun clamp(x: Float): Short = x.toInt().coerceIn(-32768, 32767).toShort()
}
