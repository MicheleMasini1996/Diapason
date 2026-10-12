package it.michele.diapason

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.michele.diapason.audio.separation.FileStereoSource
import it.michele.diapason.audio.separation.ModelStore
import it.michele.diapason.audio.separation.OrtSpectrogramModel
import it.michele.diapason.audio.separation.SongDecoder
import it.michele.diapason.separation.MdxConfig
import it.michele.diapason.separation.MdxStft
import it.michele.diapason.separation.SpectrogramModel
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.GpuDelegate
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10

/**
 * Diagnostic: time per model call (≈ 5.7 s of audio) with each runtime on this phone, and how
 * close each output is to ONNX Runtime. The .tflite model must be pushed to the app's external
 * files folder. Results go to logcat (tag DiapasonBench).
 */
@RunWith(AndroidJUnit4::class)
class SeparationBenchmarkTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val config = MdxConfig.KIM_VOCAL_2

    /** LiteRT takes NHWC [1, F, T, 4]; our spectrogram is NCHW [1, 4, F, T]. */
    private class LiteRtModel(file: File, private val c: MdxConfig, gpu: Boolean) : SpectrogramModel, AutoCloseable {
        private val delegate = if (gpu) GpuDelegate() else null
        private val interpreter = Interpreter(file, Interpreter.Options().apply {
            numThreads = 4
            if (delegate != null) addDelegate(delegate) else setUseXNNPACK(true)
        })
        private val input = ByteBuffer.allocateDirect(c.tensorSize * 4).order(ByteOrder.nativeOrder())
        private val output = ByteBuffer.allocateDirect(c.tensorSize * 4).order(ByteOrder.nativeOrder())

        override fun run(input: FloatArray, output: FloatArray) {
            val f = c.dimF
            val t = c.dimT
            val inF = this.input.asFloatBuffer()
            for (k in 0 until f) for (j in 0 until t) for (ch in 0 until 4) inF.put(input[(ch * f + k) * t + j])
            this.output.rewind()
            interpreter.run(this.input.rewind(), this.output)
            val outF = this.output.rewind().let { (it as ByteBuffer).asFloatBuffer() }
            for (k in 0 until f) for (j in 0 until t) for (ch in 0 until 4) output[(ch * f + k) * t + j] = outF.get()
        }

        override fun close() {
            interpreter.close()
            delegate?.close()
        }
    }

    private fun time(name: String, model: SpectrogramModel, input: FloatArray, reference: FloatArray?): FloatArray {
        val out = FloatArray(config.tensorSize)
        model.run(input, out) // warm-up
        val times = (0 until 3).map {
            val t0 = SystemClock.elapsedRealtime()
            model.run(input, out)
            SystemClock.elapsedRealtime() - t0
        }.sorted()
        val agreement = reference?.let { ref ->
            var s = 0.0
            var e = 0.0
            for (i in ref.indices) {
                s += ref[i] * ref[i]
                e += (ref[i] - out[i]) * (ref[i] - out[i])
            }
            " · vs ONNX %.1f dB".format(10 * log10(s / e.coerceAtLeast(1e-20)))
        }.orEmpty()
        Log.i("DiapasonBench", "%-12s %5d ms per chunk (5.7 s of audio)%s".format(name, times[1], agreement))
        return out
    }

    @Test
    fun compareRuntimes() {
        val folder = context.getExternalFilesDir(null)
        val tfliteModels = listOf("Kim_Vocal_2_float32.tflite", "Kim_Vocal_2_fp16w.tflite")
            .mapNotNull { name -> folder?.let { File(it, name) }?.takeIf { it.exists() } }
        val list = instrumentation.context.assets.list("separation").orEmpty()
        assumeTrue("needs a .tflite model and the MUSDB excerpt", tfliteModels.isNotEmpty() && "clip0_mix.flac" in list)
        val models = ModelStore(context)
        runBlocking { models.ensure {} }

        // A real spectrogram: the first chunk of the excerpt.
        val flac = File(context.cacheDir, "bench.flac")
        instrumentation.context.assets.open("separation/clip0_mix.flac").use { i -> flac.outputStream().use { i.copyTo(it) } }
        val raw = File(context.cacheDir, "bench.f32")
        val frames = runBlocking { SongDecoder.decodeToFile(flac, raw, 44_100) {} }
        val l = FloatArray(config.chunk)
        val r = FloatArray(config.chunk)
        FileStereoSource(raw, frames).use { it.read(-config.trim.toLong(), l, r, config.chunk) }
        val spec = FloatArray(config.tensorSize)
        MdxStft(config).forward(l, r, spec)

        val reference = OrtSpectrogramModel(models.modelFile, config, 4).use { time("ONNX CPU", it, spec, null) }
        for (file in tfliteModels) {
            val tag = if ("fp16" in file.name) "fp16" else "fp32"
            LiteRtModel(file, config, gpu = false).use { time("LiteRT CPU $tag", it, spec, reference) }
            try {
                LiteRtModel(file, config, gpu = true).use { time("LiteRT GPU $tag", it, spec, reference) }
            } catch (e: Throwable) {
                Log.i("DiapasonBench", "LiteRT GPU $tag not available: ${e.message}")
            }
        }
        flac.delete()
        raw.delete()
    }
}
