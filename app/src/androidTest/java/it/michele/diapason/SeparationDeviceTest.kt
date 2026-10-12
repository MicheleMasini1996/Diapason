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
import it.michele.diapason.audio.separation.FileStereoSource
import it.michele.diapason.audio.separation.ModelStore
import it.michele.diapason.audio.separation.OrtSpectrogramModel
import it.michele.diapason.audio.separation.SongDecoder
import it.michele.diapason.separation.MdxConfig
import it.michele.diapason.separation.VocalSeparator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.log10

/**
 * The whole separation on the phone: decode, model, 4-channel FLAC, then playback through the
 * stem mixer. Needs the MUSDB18 excerpt in assets/separation (generated locally) and the model
 * (downloaded, or pushed to the app's external files folder). Silent: player volume is zero.
 */
@RunWith(AndroidJUnit4::class)
class SeparationDeviceTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun asset(name: String): File? {
        val list = instrumentation.context.assets.list("separation") ?: return null
        if (name !in list) return null
        return File(context.cacheDir, name).also { f ->
            instrumentation.context.assets.open("separation/$name").use { i -> f.outputStream().use { i.copyTo(it) } }
        }
    }

    private fun decode(file: File): Pair<File, Long> {
        val raw = File(context.cacheDir, file.name + ".f32")
        val frames = runBlocking { SongDecoder.decodeToFile(file, raw, 44_100) {} }
        return raw to frames
    }

    @Test
    fun separatesWithGoodQualityAndPlaysThroughTheMixer() {
        val mix = asset("clip0_mix.flac")
        val truth = asset("clip0_true_vocals.flac")
        assumeTrue("MUSDB excerpt not packaged", mix != null && truth != null)
        val models = ModelStore(context)
        runBlocking { models.ensure {} }

        val config = MdxConfig.KIM_VOCAL_2
        val (mixRaw, frames) = decode(mix!!)
        val (truthRaw, _) = decode(truth!!)
        val stems = File(context.cacheDir, "test.stems.flac")
        val vocals = FloatArray(frames.toInt() * 2)
        var written = 0

        val started = SystemClock.elapsedRealtime()
        OrtSpectrogramModel(models.modelFile, config, 4).use { model ->
            FileStereoSource(mixRaw, frames).use { source ->
                val encoder = FlacEncoder(stems, 44_100, 4, 16)
                val block = FloatArray(config.generated * 4)
                VocalSeparator(config, model).separate(source, { vl, vr, bl, br, n ->
                    for (i in 0 until n) {
                        block[i * 4] = bl[i]; block[i * 4 + 1] = br[i]; block[i * 4 + 2] = vl[i]; block[i * 4 + 3] = vr[i]
                        vocals[(written + i) * 2] = vl[i]; vocals[(written + i) * 2 + 1] = vr[i]
                    }
                    written += n
                    encoder.write(block, n)
                })
                encoder.close()
            }
        }
        val seconds = (SystemClock.elapsedRealtime() - started) / 1000.0
        val audioSeconds = frames / 44_100.0
        val chunks = VocalSeparator(config) { _, _ -> }.chunks(frames)

        // Quality against the real vocal track.
        val truthLeft = FloatArray(frames.toInt())
        val truthRight = FloatArray(frames.toInt())
        FileStereoSource(truthRaw, frames).use { it.read(0, truthLeft, truthRight, frames.toInt()) }
        var s = 0.0
        var e = 0.0
        for (i in 0 until frames.toInt()) {
            s += truthLeft[i] * truthLeft[i] + truthRight[i] * truthRight[i]
            e += (truthLeft[i] - vocals[i * 2]).let { it * it } + (truthRight[i] - vocals[i * 2 + 1]).let { it * it }
        }
        val sdr = 10 * log10(s / e)
        Log.i("DiapasonSeparation", "SDR %.2f dB; %.1f s for %.1f s of audio (%d chunks, %.1f s per chunk); stems %d kB"
            .format(sdr, seconds, audioSeconds, chunks, seconds / chunks, stems.length() / 1000))
        assertTrue("vocals SDR $sdr dB", sdr > 10)

        // The 4-channel file plays through the stem mixer (karaoke setting).
        val engine = InstrumentationRegistry.getInstrumentation().let { inst ->
            var e2: PlayerEngine? = null
            inst.runOnMainSync { e2 = PlayerEngine.get(context) }
            e2!!
        }
        var error: PlaybackException? = null
        val listener = object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) { error = e }
        }
        instrumentation.runOnMainSync {
            engine.player.addListener(listener)
            engine.player.volume = 0f
            engine.voiceMix.voiceGain = 0f
            engine.player.setMediaItem(MediaItem.fromUri(Uri.fromFile(stems)))
            engine.player.prepare()
            engine.player.play()
        }
        var position = 0L
        val deadline = SystemClock.elapsedRealtime() + 6_000
        while (SystemClock.elapsedRealtime() < deadline && error == null && position < 1_000) {
            SystemClock.sleep(50)
            instrumentation.runOnMainSync { position = engine.player.currentPosition }
        }
        instrumentation.runOnMainSync {
            engine.player.stop()
            engine.player.removeListener(listener)
            engine.voiceMix.voiceGain = 1f
        }
        listOf(mix, truth, mixRaw, truthRaw, stems).forEach { it.delete() }
        assertTrue("stems playback: ${error?.errorCodeName} position $position", error == null && position >= 1_000)
    }

    /**
     * A full-length song (pushed as long_song.flac to the app's external folder): total time,
     * slowdown from heat over the minutes, and the size of the separated file.
     */
    @Test
    fun separatesAFullSong() {
        val song = context.getExternalFilesDir(null)?.let { File(it, "long_song.flac") }
        assumeTrue("long_song.flac not on the phone", song?.exists() == true)
        val models = ModelStore(context)
        runBlocking { models.ensure {} }
        val config = MdxConfig.KIM_VOCAL_2
        val started = SystemClock.elapsedRealtime()
        val (raw, frames) = decode(song!!)
        val decodedAt = SystemClock.elapsedRealtime()
        val stems = File(context.cacheDir, "long.stems.flac")
        val chunkTimes = ArrayList<Long>()
        var last = SystemClock.elapsedRealtime()
        OrtSpectrogramModel(models.modelFile, config, 4).use { model ->
            FileStereoSource(raw, frames).use { source ->
                val encoder = FlacEncoder(stems, 44_100, 4, 16)
                val block = FloatArray(config.generated * 4)
                VocalSeparator(config, model).separate(source, { vl, vr, bl, br, n ->
                    for (i in 0 until n) {
                        block[i * 4] = bl[i]; block[i * 4 + 1] = br[i]; block[i * 4 + 2] = vl[i]; block[i * 4 + 3] = vr[i]
                    }
                    encoder.write(block, n)
                    val now = SystemClock.elapsedRealtime()
                    chunkTimes.add(now - last)
                    last = now
                })
                encoder.close()
            }
        }
        val total = (SystemClock.elapsedRealtime() - started) / 1000.0
        val audio = frames / 44_100.0
        val firstFive = chunkTimes.take(5).average() / 1000
        val lastFive = chunkTimes.takeLast(5).average() / 1000
        Log.i(
            "DiapasonSeparation",
            "FULL SONG %.0f s of audio: total %.0f s (decode %.1f s), %d chunks, first chunks %.1f s, last chunks %.1f s, stems %.1f MB"
                .format(audio, total, (decodedAt - started) / 1000.0, chunkTimes.size, firstFive, lastFive, stems.length() / 1e6),
        )
        raw.delete()
        stems.delete()
    }
}
