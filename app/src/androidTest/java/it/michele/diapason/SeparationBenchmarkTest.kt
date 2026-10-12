package it.michele.diapason

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.michele.diapason.audio.separation.FileStereoSource
import it.michele.diapason.audio.separation.ModelStore
import it.michele.diapason.audio.separation.OrtAccelerator
import it.michele.diapason.audio.separation.OrtSpectrogramModel
import it.michele.diapason.audio.separation.SongDecoder
import it.michele.diapason.separation.MdxConfig
import it.michele.diapason.separation.MdxStft
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.log10

/**
 * Diagnostic: time per model call (≈ 5.7 s of audio) for ONE configuration per run, so a heavy
 * setup cannot exhaust the phone's memory together with another. Arguments:
 *   -e accelerator CPU|XNNPACK|NNAPI   -e threads 4   -e lean true|false
 *   -e model <file in the app's external folder>
 * The output is compared with the reference model on CPU. Results in logcat, tag DiapasonBench.
 */
@RunWith(AndroidJUnit4::class)
class SeparationBenchmarkTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val config = MdxConfig.KIM_VOCAL_2

    @Test
    fun measureOneConfiguration() {
        val list = instrumentation.context.assets.list("separation").orEmpty()
        assumeTrue("needs the MUSDB excerpt", "clip0_mix.flac" in list)
        val accelerator = OrtAccelerator.valueOf(args.getString("accelerator") ?: "CPU")
        val threads = args.getString("threads")?.toInt() ?: 4
        val lean = args.getString("lean")?.toBoolean() ?: true
        val models = ModelStore(context)
        runBlocking { models.ensure {} }
        val modelFile = args.getString("model")?.let { File(context.getExternalFilesDir(null), it) } ?: models.modelFile
        assumeTrue("model not found: $modelFile", modelFile.exists())

        // A real spectrogram: the first chunk of the excerpt.
        val flac = File(context.cacheDir, "bench.flac")
        instrumentation.context.assets.open("separation/clip0_mix.flac").use { i -> flac.outputStream().use { i.copyTo(it) } }
        val raw = File(context.cacheDir, "bench.f32")
        val frames = runBlocking { SongDecoder.decodeToFile(flac, raw, 44_100) {} }
        val l = FloatArray(config.chunk)
        val r = FloatArray(config.chunk)
        FileStereoSource(raw, frames).use { it.read(-config.trim.toLong(), l, r, config.chunk) }
        flac.delete()
        raw.delete()
        val spec = FloatArray(config.tensorSize)
        MdxStft(config).forward(l, r, spec)

        val reference = FloatArray(config.tensorSize)
        val out = FloatArray(config.tensorSize)
        val needsReference = accelerator != OrtAccelerator.CPU || modelFile != models.modelFile
        if (needsReference) OrtSpectrogramModel(models.modelFile, config, 4).use { it.run(spec, reference) }

        val created = SystemClock.elapsedRealtime()
        OrtSpectrogramModel(modelFile, config, threads, accelerator, lean).use { model ->
            val loadMs = SystemClock.elapsedRealtime() - created
            model.run(spec, out) // warm-up (some accelerators compile on first use)
            val times = (0 until 3).map {
                val t0 = SystemClock.elapsedRealtime()
                model.run(spec, out)
                SystemClock.elapsedRealtime() - t0
            }.sorted()
            val agreement = if (needsReference) {
                var s = 0.0
                var e = 0.0
                for (i in reference.indices) {
                    s += reference[i] * reference[i]
                    e += (reference[i] - out[i]) * (reference[i] - out[i])
                }
                " · vs reference %.1f dB".format(10 * log10(s / e.coerceAtLeast(1e-20)))
            } else ""
            Log.i(
                "DiapasonBench",
                "%s %s x%d lean=%s: %d ms per chunk (5.7 s of audio), load %d ms%s"
                    .format(modelFile.name, accelerator, threads, lean, times[1], loadMs, agreement),
            )
        }
    }
}
