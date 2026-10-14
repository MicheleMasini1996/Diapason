package it.michele.diapason.audio.edit

import it.michele.diapason.library.TrimRange
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * Cuts an MP3 file without decoding it: MP3 is a chain of small frames (about 26 ms each), so the
 * frames of the kept parts are copied as they are, with no loss of quality. Tags at the start
 * and end are kept. The "Xing"/"Info" frame that VBR files carry (length and seek table) is
 * written again for the new length, so players still show the right duration and seek well.
 */
internal object Mp3Cutter {

    /** One MPEG audio frame header. [version]: 3 = MPEG-1, 2 = MPEG-2, 0 = MPEG-2.5. */
    class Header(val version: Int, val layer: Int, val bitrateKbps: Int, val sampleRate: Int, val padding: Int, val channelMode: Int) {
        val samplesPerFrame: Int get() = when (layer) {
            1 -> 384
            2 -> 1152
            else -> if (version == 3) 1152 else 576
        }
        val length: Int get() = when (layer) {
            1 -> (12 * bitrateKbps * 1000 / sampleRate + padding) * 4
            2 -> 144 * bitrateKbps * 1000 / sampleRate + padding
            else -> (if (version == 3) 144 else 72) * bitrateKbps * 1000 / sampleRate + padding
        }
        /** Where a Xing/Info tag sits: after the header and the "side information". */
        val xingOffset: Int get() = 4 + if (version == 3) (if (channelMode == 3) 17 else 32) else (if (channelMode == 3) 9 else 17)

        fun sameStream(other: Header) = version == other.version && layer == other.layer && sampleRate == other.sampleRate
    }

    fun header(b: ByteBuffer, at: Int): Header? {
        if (at < 0 || at + 4 > b.limit()) return null
        val b0 = b.get(at).toInt() and 0xFF
        val b1 = b.get(at + 1).toInt() and 0xFF
        val b2 = b.get(at + 2).toInt() and 0xFF
        val b3 = b.get(at + 3).toInt() and 0xFF
        if (b0 != 0xFF || b1 and 0xE0 != 0xE0) return null
        val version = (b1 shr 3) and 3
        val layerCode = (b1 shr 1) and 3
        val bitrateIndex = (b2 shr 4) and 15
        val rateIndex = (b2 shr 2) and 3
        if (version == 1 || layerCode == 0 || bitrateIndex == 0 || bitrateIndex == 15 || rateIndex == 3) return null
        val layer = 4 - layerCode
        val bitrate = when {
            version == 3 && layer == 1 -> V1_L1
            version == 3 && layer == 2 -> V1_L2
            version == 3 -> V1_L3
            layer == 1 -> V2_L1
            else -> V2_L23
        }[bitrateIndex - 1]
        val rate = RATES[rateIndex] / when (version) {
            3 -> 1
            2 -> 2
            else -> 4
        }
        return Header(version, layer, bitrate, rate, (b2 shr 1) and 1, (b3 shr 6) and 3)
    }

    /** Returns false when [source] holds no MP3 frames (the caller then decodes it). */
    fun cut(source: File, kept: List<TrimRange>, target: File, isActive: () -> Boolean = { true }): Boolean {
        RandomAccessFile(source, "r").use { raf ->
            val data: MappedByteBuffer = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
            val size = data.limit()

            // ID3v2 tag at the start: "ID3", version, flags, size in 4 × 7 bits.
            var id3End = 0
            if (size >= 10 && data.get(0) == 'I'.code.toByte() && data.get(1) == 'D'.code.toByte() && data.get(2) == '3'.code.toByte()) {
                val tagSize = (0 until 4).fold(0) { acc, i -> (acc shl 7) or (data.get(6 + i).toInt() and 0x7F) }
                val footer = if (data.get(5).toInt() and 0x10 != 0) 10 else 0
                id3End = (10 + tagSize + footer).coerceAtMost(size)
            }

            val first = findFrame(data, id3End) ?: return false
            val firstHeader = header(data, first)!!

            // Xing/Info (or the rarer VBRI) frame: information, not sound.
            var infoFrame: IntRange? = null
            var xingAt = -1
            if (tagAt(data, first + firstHeader.xingOffset, "Xing") || tagAt(data, first + firstHeader.xingOffset, "Info")) {
                infoFrame = first until first + firstHeader.length
                xingAt = first + firstHeader.xingOffset
            } else if (tagAt(data, first + 36, "VBRI")) {
                infoFrame = first until first + firstHeader.length
            }

            // Every sound frame: where it starts and how long it is.
            val starts = ArrayList<Int>()
            val lengths = ArrayList<Int>()
            var pos = infoFrame?.let { it.last + 1 } ?: first
            var id3v1 = -1
            while (pos + 4 <= size) {
                val h = header(data, pos)
                if (h != null && h.sameStream(firstHeader) && pos + h.length <= size) {
                    starts += pos
                    lengths += h.length
                    pos += h.length
                    continue
                }
                if (size - pos == 128 && tagAt(data, pos, "TAG")) {
                    id3v1 = pos
                    break
                }
                pos = findFrame(data, pos + 1, firstHeader) ?: break
            }
            if (starts.isEmpty()) return false

            // A frame is kept when its middle is inside a kept part.
            val msPerFrame = firstHeader.samplesPerFrame * 1000.0 / firstHeader.sampleRate
            val keep = BooleanArray(starts.size) { i ->
                val mid = (i + 0.5) * msPerFrame
                kept.any { mid >= it.startMs && mid < it.endMs }
            }
            val keptCount = keep.count { it }
            if (keptCount == 0) return false

            target.outputStream().buffered(256 * 1024).use { out ->
                val chunk = ByteArray(256 * 1024)
                fun copy(from: Int, length: Int) {
                    data.position(from)
                    var left = length
                    while (left > 0) {
                        val n = minOf(left, chunk.size)
                        data.get(chunk, 0, n)
                        out.write(chunk, 0, n)
                        left -= n
                    }
                }
                if (id3End > 0) copy(0, id3End)
                if (xingAt >= 0) {
                    val info = infoFrame!!
                    val bytes = ByteArray(info.last - info.first + 1)
                    data.position(info.first)
                    data.get(bytes)
                    val keptLengths = IntArray(keptCount)
                    var k = 0
                    for (i in starts.indices) if (keep[i]) keptLengths[k++] = lengths[i]
                    rewriteXing(bytes, xingAt - info.first, keptLengths, headKept = keep[0], tailKept = keep[starts.lastIndex])
                    out.write(bytes)
                }
                var i = 0
                while (i < starts.size) {
                    if (!isActive()) throw kotlinx.coroutines.CancellationException()
                    if (!keep[i]) {
                        i++
                        continue
                    }
                    // Consecutive kept frames are copied in one go.
                    var j = i
                    while (j + 1 < starts.size && keep[j + 1] && starts[j + 1] == starts[j] + lengths[j]) j++
                    copy(starts[i], starts[j] + lengths[j] - starts[i])
                    i = j + 1
                }
                if (id3v1 >= 0) copy(id3v1, 128)
            }
            return true
        }
    }

    /**
     * A frame header at or after [from] that is followed by another one (so random bytes that
     * look like a header are not taken for a frame). With [like], only frames of that stream.
     */
    private fun findFrame(data: ByteBuffer, from: Int, like: Header? = null): Int? {
        var pos = from
        val limit = data.limit() - 4
        while (pos <= limit) {
            val h = header(data, pos)
            if (h != null && (like == null || h.sameStream(like))) {
                val next = pos + h.length
                if (next == data.limit()) return pos
                val n = header(data, next)
                if (n != null && n.sameStream(h)) return pos
            }
            pos++
        }
        return null
    }

    private fun tagAt(data: ByteBuffer, at: Int, tag: String): Boolean {
        if (at < 0 || at + tag.length > data.limit()) return false
        return tag.indices.all { data.get(at + it) == tag[it].code.toByte() }
    }

    /**
     * Updates a Xing/Info frame (in [frame], tag at [at]) for the frames of [keptLengths]: frame
     * count, byte count and the seek table; and the LAME part, if any (encoder delay and padding,
     * which only stay true if the first and last frames are kept, and its checksum).
     */
    fun rewriteXing(frame: ByteArray, at: Int, keptLengths: IntArray, headKept: Boolean, tailKept: Boolean) {
        val flags = int(frame, at + 4)
        var p = at + 8
        val total = frame.size.toLong() + keptLengths.sumOf { it.toLong() }
        if (flags and 1 != 0) {
            putInt(frame, p, keptLengths.size)
            p += 4
        }
        if (flags and 2 != 0) {
            putInt(frame, p, total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            p += 4
        }
        if (flags and 4 != 0) {
            // Entry i: where i% of the duration starts, as a fraction (0-255) of the file.
            val offsets = LongArray(keptLengths.size)
            var acc = frame.size.toLong()
            for (k in keptLengths.indices) {
                offsets[k] = acc
                acc += keptLengths[k]
            }
            for (i in 0 until 100) {
                val index = (i / 100.0 * keptLengths.size).toInt().coerceIn(0, keptLengths.lastIndex)
                frame[p + i] = (offsets[index] * 256 / total).coerceIn(0, 255).toInt().toByte()
            }
            p += 100
        }
        if (flags and 8 != 0) p += 4
        // LAME tag: 9 characters of encoder name ("LAME3.100", "Lavc58.91"…), then the details.
        if (p + 36 > frame.size || !(0 until 4).all { (frame[p + it].toInt() and 0xFF) in 0x20..0x7E }) return
        val delayPadding = p + 21
        val v = ((frame[delayPadding].toInt() and 0xFF) shl 16) or ((frame[delayPadding + 1].toInt() and 0xFF) shl 8) or (frame[delayPadding + 2].toInt() and 0xFF)
        val delay = if (headKept) v shr 12 else 0
        val padding = if (tailKept) v and 0xFFF else 0
        val nv = (delay shl 12) or padding
        frame[delayPadding] = (nv shr 16).toByte()
        frame[delayPadding + 1] = (nv shr 8).toByte()
        frame[delayPadding + 2] = nv.toByte()
        putInt(frame, p + 28, total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        val crc = crc16(frame, p + 34)
        frame[p + 34] = (crc shr 8).toByte()
        frame[p + 35] = crc.toByte()
    }

    /** CRC-16 as LAME computes it over the start of its frame. */
    fun crc16(bytes: ByteArray, length: Int): Int {
        var crc = 0
        for (i in 0 until length) {
            crc = crc xor (bytes[i].toInt() and 0xFF)
            repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor 0xA001 else crc ushr 1 }
        }
        return crc and 0xFFFF
    }

    private fun int(b: ByteArray, at: Int) =
        ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)

    private fun putInt(b: ByteArray, at: Int, v: Int) {
        b[at] = (v shr 24).toByte()
        b[at + 1] = (v shr 16).toByte()
        b[at + 2] = (v shr 8).toByte()
        b[at + 3] = v.toByte()
    }

    private val RATES = intArrayOf(44_100, 48_000, 32_000)
    private val V1_L1 = intArrayOf(32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448)
    private val V1_L2 = intArrayOf(32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384)
    private val V1_L3 = intArrayOf(32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
    private val V2_L1 = intArrayOf(32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256)
    private val V2_L23 = intArrayOf(8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)
}
