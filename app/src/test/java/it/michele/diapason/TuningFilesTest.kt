package it.michele.diapason

import it.michele.diapason.audio.analysis.Tuning
import it.michele.diapason.audio.analysis.TuningAnalyzer
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Measures the tuning of real recordings on the PC, to check the method on music: prints, for
 * each file, its tuning, how sure it is and how steady its notes are (asserts nothing). Needs
 * `-PtuningTestDir=<dir>` with mono float32 files named "<name>@<rate>.f32" (for example
 * `ffmpeg -i song.mp3 -ac 1 -f f32le "song@44100.f32"`); skipped otherwise.
 */
class TuningFilesTest {

    private val dir = System.getenv("DIAPASON_TUNING_TEST_DIR")?.takeIf { it.isNotBlank() }?.let(::File)

    private fun read(file: File): FloatArray {
        val buffer = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(buffer.remaining()).also { buffer.get(it) }
    }

    private fun measure(samples: FloatArray, rate: Int): Tuning {
        val analyzer = TuningAnalyzer(rate)
        var i = 0
        while (i < samples.size) {
            val n = minOf(8192, samples.size - i)
            analyzer.add(samples.copyOfRange(i, i + n), n, 1)
            i += n
        }
        return analyzer.finish()
    }

    private fun Tuning.text() = "%+6.1f ¢  spread %4.1f  notes %2d  steadiness %.2f  %s".format(cents, spread, notes, steadiness, if (!instruments) "voice alone" else if (clear) "clear" else "UNCLEAR")

    @Test
    fun measureRecordings() {
        assumeTrue("set -PtuningTestDir to run", dir?.isDirectory == true)
        for (file in dir!!.listFiles { f -> f.name.endsWith(".f32") }!!.sortedBy { it.name }) {
            val rate = file.name.substringAfterLast('@').removeSuffix(".f32").toInt()
            println("%-50s %s".format(file.name, measure(read(file), rate).text()))
        }
    }
}
