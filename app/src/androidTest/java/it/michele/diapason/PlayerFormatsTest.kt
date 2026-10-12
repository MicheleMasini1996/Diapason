package it.michele.diapason

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.michele.diapason.audio.player.PlayerEngine
import it.michele.diapason.audio.recorder.FlacEncoder
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/**
 * Plays a short file in every supported format through the real player (Android decoders and
 * FFmpeg, plus the stretcher at 75 % speed). The volume is zero: the test is silent.
 * WMA, AIFF and APE are not supported yet (their containers need a full FFmpeg build).
 */
@RunWith(AndroidJUnit4::class)
class PlayerFormatsTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val testContext = instrumentation.context
    private val appContext = instrumentation.targetContext

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    /** Returns null if the file played (position moved forward), else what went wrong. */
    private fun play(file: File, speed: Double): String? {
        val engine = onMain { PlayerEngine.get(appContext) }
        var error: PlaybackException? = null
        val listener = object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) {
                error = e
            }
        }
        onMain {
            engine.player.addListener(listener)
            engine.player.volume = 0f
            engine.stretch.speed = speed
            engine.player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            engine.player.prepare()
            engine.player.play()
        }
        val deadline = SystemClock.elapsedRealtime() + 6_000
        var position = 0L
        while (SystemClock.elapsedRealtime() < deadline && error == null) {
            position = onMain { engine.player.currentPosition }
            if (position > 1_000) break
            SystemClock.sleep(50)
        }
        onMain {
            engine.player.stop()
            engine.player.removeListener(listener)
            engine.stretch.speed = 1.0
        }
        val e = error
        return when {
            e != null -> "error ${e.errorCodeName}: ${e.cause?.message}"
            position <= 1_000 -> "did not advance (position $position ms)"
            else -> null
        }
    }

    /** A separated song: one 4-channel FLAC (base L/R, voice L/R), as the separation writes it. */
    @Test
    fun separatedSongPlays() {
        val file = File(appContext.cacheDir, "stems-play-test.stems.flac")
        val rate = 44_100
        val encoder = FlacEncoder(file, rate, channels = 4, bitsPerSample = 16)
        val frames = rate * 4
        val buffer = FloatArray(frames * 4) { k -> (0.3 * sin(2 * PI * (220.0 + 110 * (k % 4)) * (k / 4) / rate)).toFloat() }
        encoder.write(buffer, frames)
        encoder.close()
        try {
            for (speed in listOf(1.0, 0.75)) {
                val problem = play(file, speed)
                Log.i("DiapasonFormats", "4-channel stems @ ${(speed * 100).toInt()}% -> ${problem ?: "OK"}")
                assertNull(problem)
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun everyFormatPlaysNormallyAndSlowedDown() {
        val names = testContext.assets.list("formats")!!.sorted()
        assertTrue(names.size >= 7)
        val failures = mutableListOf<String>()
        for (name in names) {
            val file = File(appContext.cacheDir, name)
            testContext.assets.open("formats/$name").use { input -> file.outputStream().use { input.copyTo(it) } }
            for (speed in listOf(1.0, 0.75)) {
                val problem = play(file, speed)
                Log.i("DiapasonFormats", "$name @ ${(speed * 100).toInt()}% -> ${problem ?: "OK"}")
                if (problem != null) failures += "$name @ $speed: $problem"
            }
            file.delete()
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
