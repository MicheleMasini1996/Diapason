package it.michele.diapason

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import it.michele.diapason.audio.pitch.PitchDetector
import it.michele.diapason.audio.player.StretchAudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sin

/**
 * Runs the real Rubber Band engine (native code) on a device or emulator and checks the
 * promise of the player: speed changes keep the notes; transposition keeps the speed.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class StretchAudioProcessorTest {

    private val rate = 44_100
    private val channels = 2

    /** Interleaved stereo 16-bit tone: fundamental plus two harmonics, like a simple instrument. */
    private fun tone(frequency: Double, seconds: Double): ByteBuffer {
        val frames = (rate * seconds).toInt()
        val buffer = ByteBuffer.allocateDirect(frames * channels * 2).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val t = i.toDouble() / rate
            val v = 0.5 * sin(2 * PI * frequency * t) + 0.25 * sin(4 * PI * frequency * t) + 0.12 * sin(6 * PI * frequency * t)
            val s = (v * 0.6 * 32767).toInt().toShort()
            repeat(channels) { buffer.putShort(s) }
        }
        buffer.flip()
        return buffer
    }

    /** Pushes [input] through the processor like ExoPlayer does; returns the left channel. */
    private fun process(
        processor: StretchAudioProcessor,
        input: ByteBuffer,
        midway: (() -> Unit)? = null,
    ): FloatArray {
        processor.configure(AudioFormat(rate, channels, C.ENCODING_PCM_16BIT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val out = ArrayList<Float>()
        fun drain() {
            val o = processor.output.order(ByteOrder.nativeOrder())
            while (o.remaining() >= channels * 2) {
                out.add(o.short / 32768f)
                repeat(channels - 1) { o.short }
            }
        }
        val half = input.limit() / 2
        var midwayDone = midway == null
        // Feed decoder-sized slices, like ExoPlayer does.
        val slice = 4096 * channels * 2
        while (input.hasRemaining()) {
            if (!midwayDone && input.position() >= half) {
                midway!!()
                midwayDone = true
            }
            val piece = input.duplicate().order(ByteOrder.nativeOrder())
            piece.limit(minOf(input.limit(), input.position() + slice))
            while (piece.hasRemaining()) {
                processor.queueInput(piece)
                drain()
            }
            input.position(piece.position())
        }
        processor.queueEndOfStream()
        var guard = 0
        while (!processor.isEnded && guard++ < 10_000) {
            processor.queueInput(AudioProcessor.EMPTY_BUFFER)
            drain()
        }
        return out.toFloatArray()
    }

    private fun pitchAt(samples: FloatArray, centre: Int): Double {
        val window = 4096
        val detector = PitchDetector(rate, window)
        return detector.detect(samples.copyOfRange(centre - window / 2, centre + window / 2)).frequency
    }

    private fun cents(a: Double, b: Double) = abs(1200 * ln(a / b) / ln(2.0))

    @Test
    fun neutralSettingsPassAudioThroughUnchanged() {
        val input = tone(440.0, 1.0)
        val expected = input.duplicate().order(ByteOrder.nativeOrder())
        val out = process(StretchAudioProcessor(), input)
        assertEquals(rate, out.size)
        for (i in 0 until 1000) assertEquals(expected.getShort(i * 4) / 32768f, out[i], 1e-6f)
    }

    @Test
    fun halfSpeedDoublesLengthAndKeepsThePitch() {
        for (highQuality in listOf(true, false)) {
            val processor = StretchAudioProcessor().apply {
                speed = 0.5
                this.highQuality = highQuality
            }
            val out = process(processor, tone(440.0, 2.0))
            val ratio = out.size.toDouble() / (2 * rate)
            assertTrue("length ratio $ratio (R${if (highQuality) 3 else 2})", ratio in 1.95..2.05)
            val f = pitchAt(out, out.size / 2)
            assertTrue("pitch $f Hz (R${if (highQuality) 3 else 2})", cents(f, 440.0) < 5)
        }
    }

    @Test
    fun transposeOctaveKeepsTheLength() {
        val processor = StretchAudioProcessor().apply { pitchScale = 2.0 }
        val out = process(processor, tone(330.0, 2.0))
        val ratio = out.size.toDouble() / (2 * rate)
        assertTrue("length ratio $ratio", ratio in 0.97..1.03)
        val f = pitchAt(out, out.size / 2)
        assertTrue("pitch $f Hz", cents(f, 660.0) < 5)
    }

    @Test
    fun speedChangeWhilePlayingIsContinuousAndPositionStaysRight() {
        val processor = StretchAudioProcessor()
        val inputSeconds = 4.0
        // First half at normal speed, second half at 50 %: 2 s + 4 s of output.
        val out = process(processor, tone(220.0, inputSeconds), midway = { processor.speed = 0.5 })
        val outSeconds = out.size.toDouble() / rate
        assertTrue("output $outSeconds s", outSeconds in 5.8..6.2)
        assertTrue("pitch after change", cents(pitchAt(out, (rate * 4.5).toInt()), 220.0) < 5)

        // The position reported to ExoPlayer must match the song time at the end of the output.
        val mediaUs = processor.mediaDurationUs((outSeconds * 1_000_000).toLong())
        assertEquals(inputSeconds, mediaUs / 1_000_000.0, 0.15)
    }

    @Test
    fun backToNormalSpeedFlushesTheStretcherWithoutLosingAudio() {
        val processor = StretchAudioProcessor().apply { speed = 0.5 }
        val out = process(processor, tone(220.0, 4.0), midway = { processor.speed = 1.0 })
        val outSeconds = out.size.toDouble() / rate
        // 2 s of input at half speed = 4 s, then 2 s unchanged = 6 s.
        assertTrue("output $outSeconds s", outSeconds in 5.8..6.2)
    }
}
