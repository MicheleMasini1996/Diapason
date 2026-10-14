package it.michele.diapason.audio.edit

import it.michele.diapason.audio.recorder.FlacEncoder
import it.michele.diapason.audio.recorder.FlacReader
import it.michele.diapason.library.TrimRange
import java.io.File

/**
 * Cuts a FLAC file to the sample: it is decoded and encoded again, and since FLAC is lossless
 * every kept sample comes out identical. Works for the 4-channel files of separated songs too.
 */
internal object FlacCutter {

    /** Returns false for FLAC files our encoder cannot write back exactly (above 24 bits). */
    fun cut(source: File, kept: List<TrimRange>, target: File, isActive: () -> Boolean = { true }): Boolean {
        FlacReader(source).use { flac ->
            val bits = flac.bitsPerSample
            if (bits > 24 || flac.channels > 8) return false
            val outBits = if (bits <= 16) 16 else 24
            val ranges = kept.map { it.startMs * flac.sampleRate / 1000 to it.endMs * flac.sampleRate / 1000 }
            val encoder = FlacEncoder(target, flac.sampleRate, flac.channels, outBits)
            try {
                var blockStart = 0L
                var r = 0
                while (r < ranges.size) {
                    if (!isActive()) throw kotlinx.coroutines.CancellationException()
                    val n = flac.readFrame()
                    if (n == 0) break
                    val blockEnd = blockStart + n
                    // The kept parts that overlap this block (a block is about 0.1 s).
                    while (r < ranges.size && ranges[r].first < blockEnd) {
                        val from = maxOf(ranges[r].first, blockStart)
                        val to = minOf(ranges[r].second, blockEnd)
                        if (to > from) encoder.writeInts(flac.samples, (from - blockStart).toInt(), (to - from).toInt(), shift = outBits - bits)
                        if (ranges[r].second <= blockEnd) r++ else break
                    }
                    blockStart = blockEnd
                }
                encoder.close()
            } catch (e: Throwable) {
                encoder.discard()
                throw e
            }
        }
        return true
    }
}
