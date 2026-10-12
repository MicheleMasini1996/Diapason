package it.michele.diapason

import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import it.michele.diapason.audio.player.StretchAudioProcessor
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin

/**
 * Measures how much faster than real time the stretcher runs on this device, with a dense,
 * music-like stereo signal. Above 1.0 the phone keeps up; the margin is what matters.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class StretchPerformanceTest {

    private val rate = 44_100
    private val seconds = 20

    private fun music(): ByteBuffer {
        val random = Random(3)
        val frames = rate * seconds
        val buffer = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder())
        val chord = doubleArrayOf(110.0, 220.0, 277.18, 329.63, 440.0, 659.26, 880.0)
        for (i in 0 until frames) {
            val t = i.toDouble() / rate
            var v = 0.0
            for (f in chord) v += sin(2 * PI * f * t) / chord.size
            v += 0.05 * random.nextGaussian()
            val l = (v * 0.5 * 32767).toInt().coerceIn(-32768, 32767).toShort()
            val r = (v * 0.45 * 32767).toInt().coerceIn(-32768, 32767).toShort()
            buffer.putShort(l).putShort(r)
        }
        buffer.flip()
        return buffer
    }

    private fun realTimeFactor(highQuality: Boolean, speed: Double, pitch: Double): Double {
        val processor = StretchAudioProcessor().apply {
            this.highQuality = highQuality
            this.speed = speed
            pitchScale = pitch
        }
        val input = music()
        processor.configure(AudioFormat(rate, 2, C.ENCODING_PCM_16BIT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        var outputFrames = 0L
        val start = System.nanoTime()
        while (input.hasRemaining()) {
            processor.queueInput(input)
            outputFrames += processor.output.remaining() / 4
        }
        processor.queueEndOfStream()
        while (!processor.isEnded) {
            processor.queueInput(AudioProcessor.EMPTY_BUFFER)
            outputFrames += processor.output.remaining() / 4
        }
        val elapsed = (System.nanoTime() - start) / 1e9
        processor.reset()
        // Real time = how long the produced audio lasts when played.
        return (outputFrames.toDouble() / rate) / elapsed
    }

    @Test
    fun stretcherRunsFasterThanRealTime() {
        val cases = listOf(
            Triple(true, 0.5, 1.0), Triple(true, 0.75, 1.0), Triple(true, 1.0, 1.122), Triple(true, 0.7, 0.891),
            Triple(false, 0.5, 1.0), Triple(false, 0.75, 1.0),
        )
        for ((hq, speed, pitch) in cases) {
            val factor = realTimeFactor(hq, speed, pitch)
            Log.i("DiapasonPerf", "engine=${if (hq) "R3" else "R2"} speed=$speed pitch=$pitch -> ${"%.1f".format(factor)}x real time")
            assertTrue("too slow: $factor", factor > 1.5)
        }
    }
}
