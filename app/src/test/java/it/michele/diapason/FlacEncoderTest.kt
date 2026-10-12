package it.michele.diapason

import it.michele.diapason.audio.recorder.FlacEncoder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin

/**
 * Encodes with our FLAC encoder and decodes with FFmpeg (the reference): every sample must come
 * back identical and FFmpeg must report no error (it checks every frame's checksum).
 * Skipped on machines without the `ffmpeg` command.
 */
class FlacEncoderTest {

    private val ffmpeg = listOf("/usr/bin/ffmpeg", "/usr/local/bin/ffmpeg").firstOrNull { File(it).canExecute() }

    private fun expectedInts(samples: FloatArray, bits: Int): IntArray {
        val scale = ((1 shl (bits - 1)) - 1).toFloat()
        val max = (1 shl (bits - 1)) - 1
        val min = -(1 shl (bits - 1))
        return IntArray(samples.size) { (samples[it] * scale).toInt().coerceIn(min, max) }
    }

    /** Encodes, decodes with FFmpeg and compares. */
    private fun roundTrip(samples: FloatArray, rate: Int, channels: Int, bits: Int, chunk: Int = 1000) {
        assumeTrue("ffmpeg not installed", ffmpeg != null)
        val file = File.createTempFile("diapason", ".flac")
        val encoder = FlacEncoder(file, rate, channels, bits)
        val frames = samples.size / channels
        var done = 0
        val buffer = FloatArray(chunk * channels)
        while (done < frames) {
            val n = minOf(chunk, frames - done)
            System.arraycopy(samples, done * channels, buffer, 0, n * channels)
            encoder.write(buffer, n)
            done += n
        }
        encoder.close()

        val process = ProcessBuilder(ffmpeg, "-v", "error", "-i", file.path, "-f", "s32le", "-")
            .redirectErrorStream(false).start()
        val decoded = process.inputStream.readBytes()
        val errors = process.errorStream.readBytes().decodeToString()
        process.waitFor()
        file.delete()
        assertEquals("ffmpeg reported: $errors", "", errors.trim())

        val ints = ByteBuffer.wrap(decoded).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
        val got = IntArray(ints.remaining()) { ints.get(it) shr (32 - bits) }
        assertArrayEquals(expectedInts(samples, bits), got)
    }

    private fun stereo(frames: Int, f: (Int, Int) -> Double) =
        FloatArray(frames * 2) { i -> f(i / 2, i % 2).toFloat() }

    @Test
    fun stereoMusicLike24Bit() {
        val random = Random(1)
        val samples = stereo(48_000 * 3 + 123) { i, c ->
            val t = i / 48_000.0
            0.4 * sin(2 * PI * 220 * t + c) + 0.2 * sin(2 * PI * 331 * t) + 0.02 * random.nextGaussian()
        }
        roundTrip(samples, 48_000, 2, 24)
    }

    @Test
    fun identicalChannelsSilenceAndClipping() {
        // Mid/side wins on identical channels; silence uses constant subframes; loud parts clip.
        val samples = stereo(44_100 * 2) { i, _ ->
            when {
                i < 20_000 -> 0.0
                i < 40_000 -> 0.7 * sin(i * 0.05)
                else -> 1.6 * sin(i * 0.01)
            }
        }
        roundTrip(samples, 44_100, 2, 24)
    }

    @Test
    fun mono16BitWithUnusualRateAndOddLength() {
        val random = Random(2)
        val samples = FloatArray(32_000 + 77) { (0.3 * random.nextGaussian()).toFloat() }
        roundTrip(samples, 37_800, 1, 16)
    }

    @Test
    fun fourChannelStems16Bit() {
        val random = Random(4)
        val samples = FloatArray((44_100 * 2 + 5) * 4) { i ->
            val c = i % 4
            val t = i / 4
            (if (c < 2) 0.3 * sin(t * 0.03 + c) else 0.05 * random.nextGaussian()).toFloat()
        }
        roundTrip(samples, 44_100, 4, 16)
    }

    @Test
    fun longRecordingUsesMultiByteFrameNumbers() {
        // More than 2048 frames: frame numbers need 3 bytes in the header.
        val random = Random(3)
        val samples = FloatArray(4096 * 2100 + 10) { (0.01 * random.nextGaussian()).toFloat() }
        roundTrip(samples, 48_000, 1, 24, chunk = 4096 * 8)
    }
}
