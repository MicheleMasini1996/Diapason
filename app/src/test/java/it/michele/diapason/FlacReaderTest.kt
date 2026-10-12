package it.michele.diapason

import it.michele.diapason.audio.recorder.FlacEncoder
import it.michele.diapason.audio.recorder.FlacReader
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
 * Our FLAC reader must give back every sample exactly: from files of our own encoder (all the
 * channel layouts it writes) and from FFmpeg's files, which use the other ("LPC") frame type.
 */
class FlacReaderTest {

    private val ffmpeg = listOf("/usr/bin/ffmpeg", "/usr/local/bin/ffmpeg").firstOrNull { File(it).canExecute() }

    /** Interleaved test signal: tones, a silent stretch, then loud noise (each frame type). */
    private fun signal(frames: Int, channels: Int, seed: Long = 1): FloatArray {
        val random = Random(seed)
        return FloatArray(frames * channels) { k ->
            val i = k / channels
            val c = k % channels
            when {
                i in 5000 until 9200 -> 0f
                i > frames - 3000 -> (random.nextFloat() * 2 - 1) * 0.99f
                else -> (0.5 * sin(2 * PI * (220.0 * (c + 1)) * i / 44_100) + 0.01 * random.nextGaussian()).toFloat()
            }
        }
    }

    private fun expectedInts(samples: FloatArray, bits: Int): IntArray {
        val scale = ((1 shl (bits - 1)) - 1).toFloat()
        val max = (1 shl (bits - 1)) - 1
        val min = -(1 shl (bits - 1))
        return IntArray(samples.size) { (samples[it] * scale).toInt().coerceIn(min, max) }
    }

    /** Every sample of [file], interleaved. */
    private fun readAll(file: File, expectChannels: Int, expectBits: Int): IntArray {
        FlacReader(file).use { flac ->
            assertEquals(expectChannels, flac.channels)
            assertEquals(expectBits, flac.bitsPerSample)
            val out = ArrayList<Int>()
            while (true) {
                val n = flac.readFrame()
                if (n == 0) break
                for (i in 0 until n) for (c in 0 until flac.channels) out.add(flac.samples[c][i])
            }
            return out.toIntArray()
        }
    }

    private fun encode(samples: FloatArray, channels: Int, bits: Int): File {
        val file = File.createTempFile("diapason", ".flac")
        val encoder = FlacEncoder(file, 44_100, channels, bits)
        encoder.write(samples, samples.size / channels)
        encoder.close()
        return file
    }

    private fun ourRoundTrip(channels: Int, bits: Int, frames: Int = 30_001) {
        val samples = signal(frames, channels)
        val file = encode(samples, channels, bits)
        try {
            assertArrayEquals(expectedInts(samples, bits), readAll(file, channels, bits))
        } finally {
            file.delete()
        }
    }

    @Test fun mono16() = ourRoundTrip(1, 16)

    @Test fun stereo24() = ourRoundTrip(2, 24)

    @Test fun stereo16() = ourRoundTrip(2, 16)

    /** The separated voice/backing file. */
    @Test fun fourChannels16() = ourRoundTrip(4, 16)

    @Test fun sixChannels24() = ourRoundTrip(6, 24, frames = 9000)

    /** Stereo where left and right are almost the same: mid/side and left/side frames. */
    @Test
    fun correlatedStereo() {
        val frames = 20_000
        val samples = FloatArray(frames * 2) { k ->
            val i = k / 2
            val base = 0.6 * sin(2 * PI * 330.0 * i / 44_100)
            (if (k % 2 == 0) base else base * 0.98 + 0.001 * (i % 7)).toFloat()
        }
        val file = encode(samples, 2, 16)
        try {
            assertArrayEquals(expectedInts(samples, 16), readAll(file, 2, 16))
        } finally {
            file.delete()
        }
    }

    /** FFmpeg writes LPC frames, variable stereo modes and its own header blocks. */
    @Test
    fun readsFfmpegFiles() {
        assumeTrue("ffmpeg not installed", ffmpeg != null)
        for ((channels, format) in listOf(2 to "s16", 1 to "s32", 4 to "s16")) {
            val bits = if (format == "s16") 16 else 24
            val samples = signal(40_000, channels, seed = channels.toLong())
            val pcm = File.createTempFile("diapason", ".raw")
            val flac = File(pcm.path + ".flac")
            try {
                val ints = expectedInts(samples, bits)
                val buffer = ByteBuffer.allocate(ints.size * (if (bits == 16) 2 else 4)).order(ByteOrder.LITTLE_ENDIAN)
                ints.forEach { if (bits == 16) buffer.putShort(it.toShort()) else buffer.putInt(it shl 8) }
                pcm.writeBytes(buffer.array())
                val args = listOf(
                    ffmpeg!!, "-v", "error", "-y", "-f", if (bits == 16) "s16le" else "s32le", "-ar", "44100",
                    "-ac", "$channels", "-i", pcm.path, "-compression_level", "8",
                ) + (if (bits == 24) listOf("-sample_fmt", "s32", "-bits_per_raw_sample", "24") else emptyList()) + flac.path
                val process = ProcessBuilder(args).redirectErrorStream(true).start()
                val log = process.inputStream.readBytes().decodeToString()
                assertEquals("ffmpeg: $log", 0, process.waitFor())
                assertArrayEquals("$channels ch $bits bit", ints, readAll(flac, channels, bits))
            } finally {
                pcm.delete()
                flac.delete()
            }
        }
    }
}
