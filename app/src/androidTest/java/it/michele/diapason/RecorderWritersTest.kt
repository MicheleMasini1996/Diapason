package it.michele.diapason

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.michele.diapason.audio.pitch.PitchDetector
import it.michele.diapason.audio.recorder.AudioFileWriter
import it.michele.diapason.audio.recorder.RecordingFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sin

/**
 * Writes a synthetic 440 Hz tone (no microphone involved) in each recording format and reads it
 * back with the phone's own decoders: length, channels, rate and pitch must all match.
 */
@RunWith(AndroidJUnit4::class)
class RecorderWritersTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val rate = 48_000

    private class Decoded(val rate: Int, val channels: Int, val left: FloatArray)

    private fun decode(file: File): Decoded {
        val extractor = MediaExtractor().apply { setDataSource(file.path) }
        val format = extractor.getTrackFormat(0)
        extractor.selectTrack(0)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(format, null, null, 0)
        codec.start()
        val out = ArrayList<Float>()
        val info = MediaCodec.BufferInfo()
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var inputDone = false
        while (true) {
            if (!inputDone) {
                val i = codec.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                    if (n < 0) {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val o = codec.dequeueOutputBuffer(info, 10_000)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) channels = codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            if (o >= 0) {
                val shorts = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
                while (shorts.remaining() >= channels) {
                    out.add(shorts.get() / 32768f)
                    repeat(channels - 1) { shorts.get() }
                }
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
        codec.stop()
        codec.release()
        extractor.release()
        return Decoded(format.getInteger(MediaFormat.KEY_SAMPLE_RATE), channels, out.toFloatArray())
    }

    private fun check(format: RecordingFormat, channels: Int) {
        val file = File(context.cacheDir, "writer-test.${format.extension}")
        val writer = AudioFileWriter.create(format, file, rate, channels)
        val block = FloatArray(960 * channels)
        var t = 0
        repeat(100) { // 100 blocks of 20 ms = 2 s, like the recorder writes them
            for (i in 0 until 960) {
                val v = (0.5 * sin(2 * PI * 440 * t / rate)).toFloat()
                for (c in 0 until channels) block[i * channels + c] = v
                t++
            }
            writer.write(block, 960)
        }
        writer.close()

        val d = decode(file)
        file.delete()
        assertEquals(rate, d.rate)
        assertEquals(channels, d.channels)
        val seconds = d.left.size.toDouble() / rate
        assertTrue("$format length $seconds s", abs(seconds - 2.0) < 0.06)
        val f = PitchDetector(rate, 4096).detect(d.left.copyOfRange(rate / 2, rate / 2 + 4096)).frequency
        assertTrue("$format pitch $f", abs(1200 * ln(f / 440.0) / ln(2.0)) < 3)
    }

    @Test
    fun flacStereoAndMonoReadBack() {
        check(RecordingFormat.FLAC, 2)
        check(RecordingFormat.FLAC, 1)
    }

    @Test
    fun m4aStereoAndMonoReadBack() {
        check(RecordingFormat.M4A, 2)
        check(RecordingFormat.M4A, 1)
    }
}
