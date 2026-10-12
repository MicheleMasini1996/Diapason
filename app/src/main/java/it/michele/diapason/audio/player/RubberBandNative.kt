package it.michele.diapason.audio.player

import java.nio.ByteBuffer

/**
 * Thin JNI wrapper around one Rubber Band stretcher (see rubberband_jni.cpp).
 * All buffers must be direct and hold interleaved 16-bit PCM in native byte order.
 */
object RubberBandNative {
    init {
        System.loadLibrary("diapason_native")
    }

    external fun create(
        sampleRate: Int,
        channels: Int,
        finer: Boolean,
        formantPreserved: Boolean,
        timeRatio: Double,
        pitchScale: Double,
    ): Long

    external fun destroy(handle: Long)
    external fun reset(handle: Long, timeRatio: Double, pitchScale: Double)
    external fun setTimeRatio(handle: Long, ratio: Double)
    external fun setPitchScale(handle: Long, scale: Double)
    external fun setFormantPreserved(handle: Long, preserved: Boolean)
    external fun startDelay(handle: Long): Int
    external fun process(handle: Long, input: ByteBuffer?, offsetBytes: Int, frames: Int, isFinal: Boolean)
    external fun available(handle: Long): Int
    external fun retrieve(handle: Long, output: ByteBuffer, offsetBytes: Int, maxFrames: Int): Int
}
