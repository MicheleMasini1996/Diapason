package it.michele.diapason.audio.recorder

import java.io.File
import java.io.RandomAccessFile
import kotlin.math.max
import kotlin.math.min

/**
 * A small FLAC encoder ("Free Lossless Audio Codec": compressed, but every sample comes back
 * exactly). Writes a standard .flac file that any player opens.
 *
 * Why our own: Android's FLAC encoder is 16-bit only on many phones and does not write a
 * complete file header. This one records 24-bit, and the file stays playable even if the app
 * is killed mid-recording (the header is only completed at the end).
 *
 * Technique (the classic FLAC "fixed" mode): each block of 4096 samples is predicted from the
 * previous samples with a simple polynomial; only the small prediction errors are stored, with
 * Rice codes. For stereo, the best of left/right, mid/side, left/side, right/side is chosen.
 *
 * Not thread-safe: use from one thread.
 */
class FlacEncoder(
    private val file: File,
    private val sampleRate: Int,
    private val channels: Int,
    private val bitsPerSample: Int = 24,
) : AudioFileWriter {
    init {
        require(channels in 1..8) { "FLAC supports 1 to 8 channels" }
        require(bitsPerSample == 16 || bitsPerSample == 24)
        require(sampleRate in 1..655_350)
    }

    private val out = RandomAccessFile(file, "rw").apply { setLength(0) }
    private val pending = Array(channels) { IntArray(BLOCK_SIZE) }
    private var pendingCount = 0
    private var frameNumber = 0L
    private var totalSamples = 0L
    private var minFrameBytes = Int.MAX_VALUE
    private var maxFrameBytes = 0
    private val writer = BitWriter(BLOCK_SIZE * channels * 4 + 1024)
    private val scaleToInt = ((1 shl (bitsPerSample - 1)) - 1).toFloat()
    private val maxValue = (1 shl (bitsPerSample - 1)) - 1
    private val minValue = -(1 shl (bitsPerSample - 1))

    // Scratch buffers, reused for every block (no allocation while recording).
    private val side = IntArray(BLOCK_SIZE)
    private val mid = IntArray(BLOCK_SIZE)
    private val residual = IntArray(BLOCK_SIZE)

    init {
        out.write(byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte()))
        writeStreamInfo()
    }

    override fun write(samples: FloatArray, frames: Int) {
        var i = 0
        while (i < frames) {
            for (c in 0 until channels) {
                val v = (samples[i * channels + c] * scaleToInt).toInt()
                pending[c][pendingCount] = v.coerceIn(minValue, maxValue)
            }
            pendingCount++
            i++
            if (pendingCount == BLOCK_SIZE) flushBlock()
        }
    }

    /**
     * Adds [frames] samples given as whole numbers, one array per channel from index [offset]
     * (e.g. read by [FlacReader]): kept exactly, so a cut FLAC file loses nothing.
     */
    fun writeInts(channelSamples: Array<IntArray>, offset: Int, frames: Int, shift: Int = 0) {
        for (i in offset until offset + frames) {
            for (c in 0 until channels) pending[c][pendingCount] = channelSamples[c][i] shl shift
            pendingCount++
            if (pendingCount == BLOCK_SIZE) flushBlock()
        }
    }

    /** Writes the last partial block, completes the header and closes the file. */
    override fun close() {
        if (pendingCount > 0) flushBlock()
        writeStreamInfo()
        out.close()
    }

    override fun discard() {
        out.close()
        file.delete()
    }

    private fun writeStreamInfo() {
        out.seek(4)
        val w = BitWriter(64)
        w.write(1, 1) // last metadata block
        w.write(0, 7) // STREAMINFO
        w.write(34, 24)
        w.write(BLOCK_SIZE.toLong(), 16)
        w.write(BLOCK_SIZE.toLong(), 16)
        w.write(if (maxFrameBytes == 0) 0 else minFrameBytes.toLong(), 24)
        w.write(maxFrameBytes.toLong(), 24)
        w.write(sampleRate.toLong(), 20)
        w.write((channels - 1).toLong(), 3)
        w.write((bitsPerSample - 1).toLong(), 5)
        w.write(totalSamples, 36)
        repeat(4) { w.write(0, 32) } // MD5 unknown: allowed by the format
        out.write(w.bytes, 0, w.byteLength())
        out.seek(out.length())
    }

    private fun flushBlock() {
        val n = pendingCount
        val w = writer
        w.reset()

        if (channels > 2) {
            // Multichannel (e.g. separated stems): every channel coded on its own.
            writeFrameHeader(w, n, channels - 1)
            for (c in 0 until channels) writeSubframe(w, pending[c], n, bitsPerSample)
            finishFrame(w, n)
            return
        }

        // Choose the stereo decorrelation that compresses best.
        var assignment = channels - 1 // independent
        var ch0: IntArray = pending[0]
        var ch1: IntArray? = if (channels == 2) pending[1] else null
        var bps0 = bitsPerSample
        var bps1 = bitsPerSample
        if (channels == 2) {
            val left = pending[0]
            val right = pending[1]
            for (i in 0 until n) {
                side[i] = left[i] - right[i]
                mid[i] = (left[i] + right[i]) shr 1
            }
            val costL = estimateBits(left, n)
            val costR = estimateBits(right, n)
            val costS = estimateBits(side, n)
            val costM = estimateBits(mid, n)
            val options = longArrayOf(costL + costR, costL + costS, costS + costR, costM + costS)
            when (options.indices.minBy { options[it] }) {
                1 -> { assignment = 8; ch1 = side; bps1 = bitsPerSample + 1 } // left/side
                2 -> { assignment = 9; ch0 = side; bps0 = bitsPerSample + 1 } // side/right
                3 -> { assignment = 10; ch0 = mid; ch1 = side; bps1 = bitsPerSample + 1 } // mid/side
            }
        }

        writeFrameHeader(w, n, assignment)
        writeSubframe(w, ch0, n, bps0)
        if (ch1 != null) writeSubframe(w, ch1, n, bps1)
        finishFrame(w, n)
    }

    private fun finishFrame(w: BitWriter, n: Int) {
        w.alignToByte()
        val crc16 = Crc.crc16(w.bytes, w.byteLength())
        w.write(crc16.toLong(), 16)

        val length = w.byteLength()
        out.write(w.bytes, 0, length)
        minFrameBytes = min(minFrameBytes, length)
        maxFrameBytes = max(maxFrameBytes, length)
        totalSamples += n
        frameNumber++
        pendingCount = 0
    }

    private fun writeFrameHeader(w: BitWriter, n: Int, assignment: Int) {
        w.write(0x3FFE, 14) // sync code
        w.write(0, 1)
        w.write(0, 1) // fixed block size
        val sizeCode = if (n == BLOCK_SIZE) 12 else 7 // 12 = 4096; 7 = "16-bit size follows"
        w.write(sizeCode.toLong(), 4)
        w.write(sampleRateCode().toLong(), 4)
        w.write(assignment.toLong(), 4)
        w.write((if (bitsPerSample == 24) 6 else 4).toLong(), 3)
        w.write(0, 1)
        writeUtf8Number(w, frameNumber)
        if (sizeCode == 7) w.write((n - 1).toLong(), 16)
        w.write(Crc.crc8(w.bytes, w.byteLength()).toLong(), 8)
    }

    private fun sampleRateCode() = when (sampleRate) {
        88_200 -> 1
        176_400 -> 2
        192_000 -> 3
        8_000 -> 4
        16_000 -> 5
        22_050 -> 6
        24_000 -> 7
        32_000 -> 8
        44_100 -> 9
        48_000 -> 10
        96_000 -> 11
        else -> 0 // read from STREAMINFO
    }

    /** Frame numbers use the same variable-length scheme as UTF-8 (1 to 7 bytes). */
    private fun writeUtf8Number(w: BitWriter, value: Long) {
        val bytes = when {
            value < 0x80 -> 1
            value < 0x800 -> 2
            value < 0x10000 -> 3
            value < 0x200000 -> 4
            value < 0x4000000 -> 5
            value < 0x80000000L -> 6
            else -> 7
        }
        if (bytes == 1) {
            w.write(value, 8)
            return
        }
        val lead = (0xFF00 shr bytes) and 0xFF // 110xxxxx, 1110xxxx, …
        w.write(lead.toLong() or (value ushr (6 * (bytes - 1))), 8)
        for (i in bytes - 2 downTo 0) w.write(0x80L or ((value ushr (6 * i)) and 0x3F), 8)
    }

    private fun writeSubframe(w: BitWriter, x: IntArray, n: Int, bps: Int) {
        // Silence (or any constant): one value for the whole block.
        var constant = true
        for (i in 1 until n) if (x[i] != x[0]) {
            constant = false
            break
        }
        if (constant) {
            w.write(0, 1)
            w.write(0, 6) // CONSTANT
            w.write(0, 1)
            w.writeSigned(x[0], bps)
            return
        }

        val order = bestFixedOrder(x, n)
        computeResidual(x, n, order, residual)
        val residualBits = riceBits(residual, n, order)
        val verbatimBits = n.toLong() * bps
        w.write(0, 1)
        if (residualBits >= verbatimBits) {
            w.write(1, 6) // VERBATIM
            w.write(0, 1)
            for (i in 0 until n) w.writeSigned(x[i], bps)
            return
        }
        w.write((8 or order).toLong(), 6) // FIXED + order
        w.write(0, 1)
        for (i in 0 until order) w.writeSigned(x[i], bps)
        writeResidual(w, residual, n, order)
    }

    /** Rough size of a channel with its best fixed predictor, to choose the stereo mode. */
    private fun estimateBits(x: IntArray, n: Int): Long {
        val order = bestFixedOrder(x, n)
        var sum = 0L
        for (i in order until n) sum += kotlin.math.abs(fixedResidual(x, i, order))
        return sum
    }

    private fun bestFixedOrder(x: IntArray, n: Int): Int {
        if (n <= 4) return 0
        val sums = LongArray(5)
        for (i in 4 until n) {
            val e0 = x[i].toLong()
            val e1 = e0 - x[i - 1]
            val e2 = e1 - (x[i - 1].toLong() - x[i - 2])
            val e3 = e2 - ((x[i - 1].toLong() - x[i - 2]) - (x[i - 2].toLong() - x[i - 3]))
            val e4 = e3 - (((x[i - 1].toLong() - x[i - 2]) - (x[i - 2].toLong() - x[i - 3])) -
                ((x[i - 2].toLong() - x[i - 3]) - (x[i - 3].toLong() - x[i - 4])))
            sums[0] += kotlin.math.abs(e0)
            sums[1] += kotlin.math.abs(e1)
            sums[2] += kotlin.math.abs(e2)
            sums[3] += kotlin.math.abs(e3)
            sums[4] += kotlin.math.abs(e4)
        }
        return sums.indices.minBy { sums[it] }
    }

    private fun fixedResidual(x: IntArray, i: Int, order: Int): Long = when (order) {
        0 -> x[i].toLong()
        1 -> x[i].toLong() - x[i - 1]
        2 -> x[i].toLong() - 2L * x[i - 1] + x[i - 2]
        3 -> x[i].toLong() - 3L * x[i - 1] + 3L * x[i - 2] - x[i - 3]
        else -> x[i].toLong() - 4L * x[i - 1] + 6L * x[i - 2] - 4L * x[i - 3] + x[i - 4]
    }

    private fun computeResidual(x: IntArray, n: Int, order: Int, r: IntArray) {
        for (i in order until n) r[i] = fixedResidual(x, i, order).toInt()
    }

    private fun zigzag(v: Int): Long = ((v.toLong() shl 1) xor (v.toLong() shr 63)) and 0xFFFFFFFFFL

    /** Best partition order and Rice parameters: returns the number of bits needed. */
    private fun riceBits(r: IntArray, n: Int, order: Int): Long = planResidual(r, n, order, null)

    private fun writeResidual(w: BitWriter, r: IntArray, n: Int, order: Int) {
        planResidual(r, n, order, w)
    }

    /**
     * Splits the residual into 2^p partitions, each with its own Rice parameter k (each value u
     * is written as u >> k in unary plus the k low bits). Tries every possible p and keeps the
     * cheapest; with a [w] it also writes the result.
     */
    private fun planResidual(r: IntArray, n: Int, order: Int, w: BitWriter?): Long {
        var bestP = 0
        var bestBits = Long.MAX_VALUE
        var maxP = 0
        while (maxP < 8 && n % (1 shl (maxP + 1)) == 0 && (n shr (maxP + 1)) > order) maxP++
        for (p in 0..maxP) {
            var bits = 2L + 4
            val parts = 1 shl p
            val partSize = n shr p
            for (part in 0 until parts) {
                val start = if (part == 0) order else part * partSize
                val end = (part + 1) * partSize
                bits += 5 + bestRice(r, start, end).second
            }
            if (bits < bestBits) {
                bestBits = bits
                bestP = p
            }
        }
        if (w != null) {
            w.write(1, 2) // RICE2: 5-bit parameters (needed for 24-bit audio)
            w.write(bestP.toLong(), 4)
            val parts = 1 shl bestP
            val partSize = n shr bestP
            for (part in 0 until parts) {
                val start = if (part == 0) order else part * partSize
                val end = (part + 1) * partSize
                val k = bestRice(r, start, end).first
                w.write(k.toLong(), 5)
                for (i in start until end) w.writeRice(zigzag(r[i]), k)
            }
        }
        return bestBits
    }

    /** Rice parameter for r[start until end] and its cost in bits. */
    private fun bestRice(r: IntArray, start: Int, end: Int): Pair<Int, Long> {
        val count = end - start
        if (count <= 0) return 0 to 0L
        var sum = 0L
        for (i in start until end) sum += zigzag(r[i])
        val mean = sum / count
        var guess = 0
        while (guess < 30 && (1L shl (guess + 1)) <= mean) guess++
        var bestK = guess
        var bestCost = Long.MAX_VALUE
        for (k in max(0, guess - 1)..min(30, guess + 1)) {
            var cost = count.toLong() * (k + 1)
            for (i in start until end) cost += zigzag(r[i]) shr k
            if (cost < bestCost) {
                bestCost = cost
                bestK = k
            }
        }
        return bestK to bestCost
    }

    companion object {
        const val BLOCK_SIZE = 4096
    }
}

/** Big-endian bit writer, as FLAC requires. */
internal class BitWriter(initialBytes: Int) {
    var bytes = ByteArray(initialBytes)
        private set
    private var bitPos = 0L

    fun reset() {
        bitPos = 0
        java.util.Arrays.fill(bytes, 0.toByte())
    }

    fun byteLength(): Int = ((bitPos + 7) / 8).toInt()

    fun alignToByte() {
        bitPos = (bitPos + 7) / 8 * 8
    }

    /** Writes the low [bits] bits of [value] (bits ≤ 57). */
    fun write(value: Long, bits: Int) {
        if (bits == 0) return
        ensure(bits)
        var remaining = bits
        while (remaining > 0) {
            val byteIndex = (bitPos ushr 3).toInt()
            val bitInByte = (bitPos and 7).toInt()
            val free = 8 - bitInByte
            val take = min(free, remaining)
            val chunk = ((value ushr (remaining - take)) and ((1L shl take) - 1)).toInt()
            bytes[byteIndex] = (bytes[byteIndex].toInt() or (chunk shl (free - take))).toByte()
            bitPos += take
            remaining -= take
        }
    }

    fun writeSigned(value: Int, bits: Int) = write(value.toLong() and ((1L shl bits) - 1), bits)

    /** Rice code: quotient in unary (zeros then a one), then [k] low bits. */
    fun writeRice(u: Long, k: Int) {
        var q = u ushr k
        while (q > 0) {
            val zeros = min(q, 32L).toInt()
            write(0, zeros)
            q -= zeros
        }
        write(1, 1)
        write(u and ((1L shl k) - 1), k)
    }

    private fun ensure(extraBits: Int) {
        val needed = ((bitPos + extraBits + 7) / 8).toInt() + 8
        if (needed > bytes.size) bytes = bytes.copyOf(max(needed, bytes.size * 2))
    }
}

/** The two checksums used by FLAC frames. */
internal object Crc {
    private val table8 = IntArray(256) { i ->
        var c = i
        repeat(8) { c = if (c and 0x80 != 0) (c shl 1) xor 0x07 else c shl 1 }
        c and 0xFF
    }
    private val table16 = IntArray(256) { i ->
        var c = i shl 8
        repeat(8) { c = if (c and 0x8000 != 0) (c shl 1) xor 0x8005 else c shl 1 }
        c and 0xFFFF
    }

    fun crc8(data: ByteArray, length: Int): Int {
        var crc = 0
        for (i in 0 until length) crc = table8[(crc xor (data[i].toInt() and 0xFF)) and 0xFF]
        return crc
    }

    fun crc16(data: ByteArray, length: Int): Int {
        var crc = 0
        for (i in 0 until length) crc = ((crc shl 8) xor table16[((crc ushr 8) xor (data[i].toInt() and 0xFF)) and 0xFF]) and 0xFFFF
        return crc
    }
}
