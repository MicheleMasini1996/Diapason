package it.michele.diapason

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.michele.diapason.audio.player.PlayerEngine
import it.michele.diapason.audio.recorder.FlacEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/**
 * A take is mixed by song time: after every seek, the mixer must know exactly where in the song
 * the audio comes from (stereo songs and separated 4-channel ones).
 */
@RunWith(AndroidJUnit4::class)
class VoiceLayerTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun song(channels: Int, name: String): File {
        val rate = 44_100
        val file = File(context.cacheDir, name)
        val encoder = FlacEncoder(file, rate, channels, 16)
        val frames = rate * 12
        encoder.write(FloatArray(frames * channels) { k -> (0.2 * sin(2 * PI * 440.0 * (k / channels) / rate)).toFloat() }, frames)
        encoder.close()
        return file
    }

    /** Seeks to [ms] and returns where the mixer thinks the audio starts, in ms. */
    private fun startAfterSeek(engine: PlayerEngine, ms: Long): Long {
        onMain {
            engine.player.seekTo(ms)
            engine.player.play()
        }
        val deadline = SystemClock.elapsedRealtime() + 5_000
        var start = -1L
        while (SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(50)
            start = engine.voiceMix.lastStartFrame * 1000 / 44_100
            if (start >= ms - 1_000 && onMain { engine.player.isPlaying }) break
        }
        onMain { engine.player.pause() }
        return start
    }

    private fun check(channels: Int) {
        val file = song(channels, "voice-layer-$channels.flac")
        val engine = onMain { PlayerEngine.get(context) }
        try {
            onMain {
                engine.player.volume = 0f
                engine.player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
                engine.player.prepare()
            }
            for (target in listOf(3_000L, 7_000L, 1_500L)) {
                val start = startAfterSeek(engine, target)
                val frame = engine.voiceMix.lastStartFrame
                // Playback restarts at the first whole FLAC block (4096 samples, 93 ms) after the
                // target: the mixer must know that exact block, not just the target.
                assertTrue("$channels ch, seek to $target: starts at $start ms", start in target..target + 93)
                assertEquals("$channels ch, seek to $target: frame $frame is a block start", 0L, frame % 4096)
            }
        } finally {
            onMain {
                engine.player.stop()
                engine.player.volume = 1f
            }
            file.delete()
        }
    }

    @Test fun stereoSong() = check(2)

    @Test fun separatedSong() = check(4)
}
