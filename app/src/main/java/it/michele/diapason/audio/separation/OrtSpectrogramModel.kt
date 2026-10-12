package it.michele.diapason.audio.separation

import ai.onnxruntime.providers.NNAPIFlags
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import it.michele.diapason.separation.MdxConfig
import it.michele.diapason.separation.SpectrogramModel
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.EnumSet

/** How ONNX Runtime executes the model. */
enum class OrtAccelerator {
    /** ONNX Runtime's own processor kernels. */
    CPU,
    /** XNNPACK: kernels tuned for phone processors. */
    XNNPACK,
    /** Android's neural-network API (may use the GPU or the AI chip). */
    NNAPI,
}

/** Runs the model with ONNX Runtime. */
class OrtSpectrogramModel(
    modelFile: File,
    config: MdxConfig,
    threads: Int,
    accelerator: OrtAccelerator = OrtAccelerator.CPU,
    /** Allocate only what each step needs, instead of big reserved blocks (phones have little RAM). */
    leanMemory: Boolean = true,
) : SpectrogramModel, AutoCloseable {

    // No usage statistics leave the phone.
    private val env = OrtEnvironment.getEnvironment().apply { setTelemetry(false) }
    private val session: OrtSession = env.createSession(
        modelFile.path,
        OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            if (leanMemory) {
                setMemoryPatternOptimization(false)
                setCPUArenaAllocator(false)
            }
            when (accelerator) {
                OrtAccelerator.CPU -> setIntraOpNumThreads(threads)
                OrtAccelerator.XNNPACK -> {
                    // XNNPACK has its own thread pool; ONNX Runtime's must stay at one thread.
                    setIntraOpNumThreads(1)
                    addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
                }
                OrtAccelerator.NNAPI -> {
                    setIntraOpNumThreads(threads)
                    addNnapi(EnumSet.of(NNAPIFlags.USE_FP16))
                }
            }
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
