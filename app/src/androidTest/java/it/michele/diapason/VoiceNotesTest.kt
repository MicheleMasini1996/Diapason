package it.michele.diapason

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.michele.diapason.audio.mic.PitchTrack
import it.michele.diapason.audio.pitch.NoteMath
import it.michele.diapason.audio.recorder.FlacEncoder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/**
 * A separated song is one 4-channel FLAC: backing L/R, then voice L/R. The voice notes must come
 * from channels 2-3 only, read with the phone's own FLAC decoder.
 */
@RunWith(AndroidJUnit4::class)
class VoiceNotesTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val rate = 44_100

    @Test
    fun notesComeFromTheVoiceChannelsOnly() = runBlocking<Unit> {
        val file = File(context.cacheDir, "stems-test.flac")
        val backing = 220.0 // A3, louder than the voice
        val voice = 329.63 // E4
        val seconds = 4
        val encoder = FlacEncoder(file, rate, channels = 4, bitsPerSample = 16)
        run {
            val block = 4096
            val buffer = FloatArray(block * 4)
            var t = 0
            while (t < rate * seconds) {
                val n = minOf(block, rate * seconds - t)
                for (i in 0 until n) {
                    val b = 0.6f * sin(2 * PI * backing * (t + i) / rate).toFloat()
                    val v = 0.3f * sin(2 * PI * voice * (t + i) / rate).toFloat()
                    buffer[i * 4] = b
                    buffer[i * 4 + 1] = b
                    buffer[i * 4 + 2] = v
                    buffer[i * 4 + 3] = v
                }
                encoder.write(buffer, n)
                t += n
            }
            encoder.close()
        }

        val track = PitchTrack.analyze(file, only = 2..3)
        assertNotNull(track)
        track!!
        assertEquals(seconds.toDouble(), track.durationSeconds, 0.2)
        val voiced = track.hz.filter { !it.isNaN() }
        assertTrue("most of the track has a note", voiced.size > track.hz.size * 0.8)
        val midi = voiced.sorted()[voiced.size / 2].toDouble().let { NoteMath.frequencyToMidi(it) }
        assertEquals("the voice (E4), not the backing (A3)", 64.0, midi, 0.1)
        file.delete()
    }
}
