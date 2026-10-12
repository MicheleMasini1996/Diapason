package it.michele.diapason.audio.separation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import it.michele.diapason.separation.MdxConfig
import it.michele.diapason.separation.SpectrogramModel
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/** Runs the model with ONNX Runtime on the phone's processor. */
class OrtSpectrogramModel(modelFile: File, config: MdxConfig, threads: Int) : SpectrogramModel, AutoCloseable {

    // No usage statistics leave the phone.
    private val env = OrtEnvironment.getEnvironment().apply { setTelemetry(false) }
    private val session: OrtSession = env.createSession(
        modelFile.path,
        OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(threads)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        },
    )
    private val shape = longArrayOf(1, 4, config.dimF.toLong(), config.dimT.toLong())
    // One direct buffer reused for every call: no 12 MB allocation per chunk.
    private val input: FloatBuffer = ByteBuffer.allocateDirect(config.tensorSize * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    override fun run(input: FloatArray, output: FloatArray) {
        this.input.clear()
        this.input.put(input)
        this.input.flip()
        OnnxTensor.createTensor(env, this.input, shape).use { tensor ->
            session.run(mapOf(INPUT_NAME to tensor)).use { result ->
                (result[0] as OnnxTensor).floatBuffer.get(output)
            }
        }
    }

    override fun close() = session.close()

    private companion object {
        const val INPUT_NAME = "input"
    }
}
