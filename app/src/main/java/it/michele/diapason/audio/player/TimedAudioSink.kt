package it.michele.diapason.audio.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer

/**
 * Where in the song the audio being handed to the output comes from. The audio processors only
 * see a stream of samples; this tells the voice mixer the song time of that stream, so a take
 * can be lined up to the sample, also after seeks and loop jumps.
 */
class StreamClock {
    /** Song time (µs) of the first sample of the buffer currently being played out. */
    @Volatile var bufferStartUs: Long = 0
}

/** Passes everything to [sink], noting the song time of each new buffer in [clock]. */
@OptIn(UnstableApi::class)
class TimedAudioSink(sink: AudioSink, private val clock: StreamClock) : ForwardingAudioSink(sink) {
    private var streamOffsetUs = 0L
    private var current: ByteBuffer? = null

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        streamOffsetUs = outputStreamOffsetUs
        super.setOutputStreamOffsetUs(outputStreamOffsetUs)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        // The same buffer comes back until it is fully consumed: only a new one moves the clock.
        if (buffer !== current) {
            current = buffer
            clock.bufferStartUs = presentationTimeUs - streamOffsetUs
        }
        val consumed = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        if (consumed) current = null
        return consumed
    }

    override fun flush() {
        current = null
        super.flush()
    }
}
