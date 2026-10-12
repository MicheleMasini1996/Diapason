package it.michele.diapason.audio.recorder

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * Reads a FLAC file frame by frame, as whole-number samples per channel.
 *
 * Why our own: some phones' decoders (e.g. Samsung's) accept a 4-channel FLAC, like the
 * separated voice/backing file, but return no sound. This reader handles every FLAC file: the
 * "fixed" frames our [FlacEncoder] writes and the "LPC" frames of other encoders.
 *
 * Not thread-safe: use from one thread.
 */
class FlacReader(file: File) : AutoCloseable {

    private val bits = BitReader(file.inputStream())

    val sampleRate: Int
    val channels: Int
    val bitsPerSample: Int
    /** Samples per channel in the whole file, or 0 when the file does not say. */
    val totalSamples: Long

    /** The samples of the last frame read: [channels] arrays, valid up to the size [readFrame] returned. */
    var samples: Array<IntArray> = emptyArray()
        private set

    private var decoded = 0L

    init {
        try {
            if (bits.read(32) != 0x664C6143L) throw IOException("Not a FLAC file") // "fLaC"
            var rate = 0
            var ch = 0
            var bps = 0
            var total = 0L
            do {
                val last = bits.read(1) == 1L
                val type = bits.read(7).toInt()
                val length = bits.read(24).toInt()
                if (type == 0) { // STREAMINFO
                    bits.read(16 + 16 + 24 + 24) // block and frame sizes
                    rate = bits.read(20).toInt()
                    ch = bits.read(3).toInt() + 1
                    bps = bits.read(5).toInt() + 1
                    total = bits.read(36)
                    bits.skipBytes(16) // MD5
                } else {
                    bits.skipBytes(length)
                }
            } while (!last)
            if (rate == 0) throw IOException("FLAC without STREAMINFO")
            sampleRate = rate
            channels = ch
            bitsPerSample = bps
            totalSamples = total
        } catch (e: Exception) {
            bits.close()
            throw e
        }
    }

    /** Decodes the next frame into [samples]; returns its length, or 0 at the end of the file. */
    fun readFrame(): Int {
        if (totalSamples in 1..decoded || bits.atEnd()) return 0
        if (bits.read(15) != 0x7FFCL) throw IOException("FLAC frame sync lost")
        bits.read(1) // blocking strategy
        val sizeCode = bits.read(4).toInt()
        val rateCode = bits.read(4).toInt()
        val assignment = bits.read(4).toInt()
        val depthCode = bits.read(3).toInt()
        bits.read(1)
        readUtf8Number()
        val n = when (sizeCode) {
            1 -> 192
            in 2..5 -> 576 shl (sizeCode - 2)
            6 -> bits.read(8).toInt() + 1
            7 -> bits.read(16).toInt() + 1
            in 8..15 -> 256 shl (sizeCode - 8)
            else -> throw IOException("Bad FLAC block size")
        }
        when (rateCode) {
            12 -> bits.read(8)
            13, 14 -> bits.read(16)
        }
        bits.read(8) // header CRC
        val depth = when (depthCode) {
            1 -> 8
            2 -> 12
            4 -> 16
            5 -> 20
            6 -> 24
            7 -> 32
            else -> bitsPerSample
        }
        val frameChannels = if (assignment < 8) assignment + 1 else 2
        if (samples.size != frameChannels || samples[0].size < n) samples = Array(frameChannels) { IntArray(maxOf(n, 4096)) }
        for (c in 0 until frameChannels) {
            // The "side" channel needs one more bit.
            val side = (assignment == 8 && c == 1) || (assignment == 9 && c == 0) || (assignment == 10 && c == 1)
            readSubframe(samples[c], n, if (side) depth + 1 else depth)
        }
        decorrelate(assignment, n)
        bits.alignToByte()
        bits.read(16) // frame CRC
        decoded += n
        return n
    }

    private fun readUtf8Number() {
        val first = bits.read(8).toInt()
        var more = 0
        var mask = 0x80
        while (first and mask != 0) {
            more++
            mask = mask shr 1
        }
        repeat((more - 1).coerceAtLeast(0)) { bits.read(8) }
    }

    private fun readSubframe(x: IntArray, n: Int, depth: Int) {
        bits.read(1)
        val type = bits.read(6).toInt()
        val wasted = if (bits.read(1) == 1L) bits.unary() + 1 else 0
        val bps = depth - wasted
        when {
            type == 0 -> x.fill(bits.signed(bps), 0, n)
            type == 1 -> for (i in 0 until n) x[i] = bits.signed(bps)
            type in 8..12 -> {
                val order = type - 8
                for (i in 0 until order) x[i] = bits.signed(bps)
                readResidual(x, n, order)
                restoreFixed(x, n, order)
            }
            type >= 32 -> {
                val order = (type and 31) + 1
                for (i in 0 until order) x[i] = bits.signed(bps)
                val precision = bits.read(4).toInt() + 1
                val shift = bits.signed(5)
                val coefs = IntArray(order) { bits.signed(precision) }
                readResidual(x, n, order)
                for (i in order until n) {
                    var sum = 0L
                    for (j in 0 until order) sum += coefs[j].toLong() * x[i - 1 - j]
                    x[i] += (sum shr shift).toInt()
                }
            }
            else -> throw IOException("Bad FLAC subframe type $type")
        }
        if (wasted > 0) for (i in 0 until n) x[i] = x[i] shl wasted
    }

    /** Rice-coded prediction errors, written into x[order until n]. */
    private fun readResidual(x: IntArray, n: Int, order: Int) {
        val method = bits.read(2).toInt()
        if (method > 1) throw IOException("Bad FLAC residual coding")
        val paramBits = if (method == 0) 4 else 5
        val escape = (1 shl paramBits) - 1
        val partitionOrder = bits.read(4).toInt()
        val parts = 1 shl partitionOrder
        var i = order
        for (p in 0 until parts) {
            val count = (n shr partitionOrder) - if (p == 0) order else 0
            val k = bits.read(paramBits).toInt()
            if (k == escape) {
                val raw = bits.read(5).toInt()
                repeat(count) { x[i++] = if (raw == 0) 0 else bits.signed(raw) }
            } else {
                repeat(count) {
                    val u = (bits.unary().toLong() shl k) or bits.read(k)
                    x[i++] = ((u ushr 1) xor -(u and 1)).toInt()
                }
            }
        }
    }

    private fun restoreFixed(x: IntArray, n: Int, order: Int) {
        for (i in order until n) {
            x[i] += when (order) {
                0 -> 0
                1 -> x[i - 1]
                2 -> 2 * x[i - 1] - x[i - 2]
                3 -> 3 * x[i - 1] - 3 * x[i - 2] + x[i - 3]
                else -> 4 * x[i - 1] - 6 * x[i - 2] + 4 * x[i - 3] - x[i - 4]
            }
        }
    }

    /** Stereo frames may store left/side, side/right or mid/side: back to left and right. */
    private fun decorrelate(assignment: Int, n: Int) {
        val a = samples.getOrNull(0) ?: return
        val b = samples.getOrNull(1) ?: return
        when (assignment) {
            8 -> for (i in 0 until n) b[i] = a[i] - b[i]
            9 -> for (i in 0 until n) a[i] += b[i]
            10 -> for (i in 0 until n) {
                val side = b[i]
                val mid = (a[i] shl 1) or (side and 1)
                a[i] = (mid + side) shr 1
                b[i] = (mid - side) shr 1
            }
        }
    }

    override fun close() = bits.close()
}

/** Big-endian bit reader over a stream, as FLAC requires. */
private class BitReader(private val input: InputStream) : AutoCloseable {
    private val buffer = ByteArray(64 * 1024)
    private var length = 0
    private var position = 0
    /** The low [available] bits of [cache] are the next bits of the stream. */
    private var cache = 0L
    private var available = 0

    private fun nextByte(): Int {
        if (position == length) {
            length = input.read(buffer)
            position = 0
            if (length <= 0) {
                length = 0
                throw EOFException()
            }
        }
        return buffer[position++].toInt() and 0xFF
    }

    /** Reads [count] bits (0 to 32) as an unsigned number. */
    fun read(count: Int): Long {
        if (count == 0) return 0
        if (count > 32) return (read(count - 32) shl 32) or read(32)
        while (available < count) {
            cache = (cache shl 8) or nextByte().toLong()
            available += 8
        }
        available -= count
        return (cache ushr available) and ((1L shl count) - 1)
    }

    /** Reads [count] bits as a two's-complement number. */
    fun signed(count: Int): Int {
        val v = read(count)
        return ((v shl (64 - count)) shr (64 - count)).toInt()
    }

    /** Counts zeros up to the next one bit (which is consumed too). */
    fun unary(): Int {
        var zeros = 0
        while (true) {
            if (available == 0) {
                cache = nextByte().toLong()
                available = 8
            }
            val bits = cache and ((1L shl available) - 1)
            if (bits == 0L) {
                zeros += available
                available = 0
                continue
            }
            val leading = java.lang.Long.numberOfLeadingZeros(bits) - (64 - available)
            zeros += leading
            available -= leading + 1
            return zeros
        }
    }

    fun alignToByte() {
        available -= available % 8
    }

    fun skipBytes(count: Int) {
        alignToByte()
        repeat(count) { read(8) }
    }

    /** True at a byte boundary with nothing left to read. */
    fun atEnd(): Boolean {
        if (available >= 8) return false
        if (position < length) return false
        length = input.read(buffer).coerceAtLeast(0)
        position = 0
        return length == 0
    }

    override fun close() = input.close()
}
