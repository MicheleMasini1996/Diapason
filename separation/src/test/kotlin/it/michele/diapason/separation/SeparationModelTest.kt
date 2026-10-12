package it.michele.diapason.separation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.log10

/**
 * Runs the Kotlin separation with the real model (desktop ONNX Runtime) on MUSDB18 clips and
 * compares it with the Python reference. Needs `-PsepTestDir=<dir>` containing model.onnx and
 * clipN_mix.f32 / clipN_py_vocals.f32 / clipN_true_vocals.f32 (stereo float32); skipped otherwise.
 */
class SeparationModelTest {

    private val dir = System.getenv("DIAPASON_SEP_TEST_DIR")?.takeIf { it.isNotBlank() }?.let(::File)

    private fun readStereo(file: File): Pair<FloatArray, FloatArray> {
        val buffer = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val frames = buffer.remaining() / 2
        val l = FloatArray(frames)
        val r = FloatArray(frames)
        for (i in 0 until frames) {
            l[i] = buffer.get()
            r[i] = buffer.get()
        }
        return l to r
    }

    /** Signal-to-distortion ratio in dB (higher = closer). */
    private fun sdr(refL: FloatArray, refR: FloatArray, estL: FloatArray, estR: FloatArray): Double {
        var s = 0.0
        var e = 0.0
        for (i in refL.indices) {
            s += refL[i] * refL[i] + refR[i] * refR[i]
            e += (refL[i] - estL[i]).let { it * it } + (refR[i] - estR[i]).let { it * it }
        }
        return 10 * log10(s / e.coerceAtLeast(1e-12))
    }

    @Test
    fun kotlinMatchesPythonReference() {
        assumeTrue("set -PsepTestDir to run", dir != null && File(dir, "model.onnx").exists())
        val env = OrtEnvironment.getEnvironment()
        val options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(4) }
        val session = env.createSession(File(dir!!, "model.onnx").path, options)
        val config = MdxConfig.KIM_VOCAL_2
        val shape = longArrayOf(1, 4, config.dimF.toLong(), config.dimT.toLong())
        val model = SpectrogramModel { input, output ->
            OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape).use { tensor ->
                session.run(mapOf("input" to tensor)).use { result ->
                    (result[0] as OnnxTensor).floatBuffer.get(output)
                }
            }
        }
        val separator = VocalSeparator(config, model)
        var clip = 0
        while (File(dir, "clip${clip}_mix.f32").exists()) {
            val (mixL, mixR) = readStereo(File(dir, "clip${clip}_mix.f32"))
            val (pyL, pyR) = readStereo(File(dir, "clip${clip}_py_vocals.f32"))
            val (trueL, trueR) = readStereo(File(dir, "clip${clip}_true_vocals.f32"))
            val vocL = FloatArray(mixL.size)
            val vocR = FloatArray(mixL.size)
            var pos = 0
            separator.separate(FloatArraySource(mixL, mixR), { vl, vr, _, _, n ->
                vl.copyInto(vocL, pos, 0, n)
                vr.copyInto(vocR, pos, 0, n)
                pos += n
            })
            val agreement = sdr(pyL, pyR, vocL, vocR)
            val quality = sdr(trueL, trueR, vocL, vocR)
            val pythonQuality = sdr(trueL, trueR, pyL, pyR)
            println("clip$clip: Kotlin vs Python ${"%.1f".format(agreement)} dB; vocals SDR Kotlin ${"%.2f".format(quality)} / Python ${"%.2f".format(pythonQuality)}")
            assertTrue("Kotlin output differs from Python: $agreement dB", agreement > 40)
            clip++
        }
        assertTrue(clip > 0)
        session.close()
    }
}
