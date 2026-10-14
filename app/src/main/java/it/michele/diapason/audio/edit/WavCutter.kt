package it.michele.diapason.audio.edit

import it.michele.diapason.library.TrimRange
import java.io.File
import java.io.RandomAccessFile

/**
 * Cuts a WAV file: the sound is stored as plain samples, so the bytes of the kept parts are
 * copied exactly. The format chunk is kept; other chunks (text tags…) are left out.
 */
internal object WavCutter {

    /** Returns false when [source] is not a WAV file it can read (the caller then decodes it). */
    fun cut(source: File, kept: List<TrimRange>, target: File, isActive: () -> Boolean = { true }): Boolean {
        RandomAccessFile(source, "r").use { raf ->
            val fileSize = raf.length()
            if (fileSize < 12) return false
            val head = ByteArray(12)
            raf.readFully(head)
            if (String(head, 0, 4, Charsets.US_ASCII) != "RIFF" || String(head, 8, 4, Charsets.US_ASCII) != "WAVE") return false

            var fmt: ByteArray? = null
            var dataStart = -1L
            var dataSize = 0L
            var pos = 12L
            val chunk = ByteArray(8)
            while (pos + 8 <= fileSize) {
                raf.seek(pos)
                raf.readFully(chunk)
                val id = String(chunk, 0, 4, Charsets.US_ASCII)
                val size = le32(chunk, 4)
                if (id == "fmt ") {
                    fmt = ByteArray(size.toInt().coerceAtMost(1024)).also { raf.readFully(it) }
                } else if (id == "data") {
                    dataStart = pos + 8
                    // 0 or too big: a file written while recording, never finished; the data runs to the end.
                    dataSize = if (size == 0L || dataStart + size > fileSize) fileSize - dataStart else size
                    break
                }
                pos += 8 + size + (size and 1)
            }
            val format = fmt ?: return false
            if (dataStart < 0 || format.size < 16) return false
            val sampleRate = le32(format, 4)
            val blockAlign = (format[12].toInt() and 0xFF) or ((format[13].toInt() and 0xFF) shl 8)
            if (sampleRate <= 0 || blockAlign <= 0) return false
            val frames = dataSize / blockAlign

            val ranges = kept.map { k ->
                (k.startMs * sampleRate / 1000).coerceIn(0, frames) to (k.endMs * sampleRate / 1000).coerceIn(0, frames)
            }.filter { it.second > it.first }
            val keptBytes = ranges.sumOf { (it.second - it.first) * blockAlign }
            if (keptBytes == 0L || keptBytes > 0xFFFF_FFF0L) return false

            target.outputStream().buffered(256 * 1024).use { out ->
                fun word(v: Long) = out.write(byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte()))
                out.write("RIFF".toByteArray(Charsets.US_ASCII))
                word(4 + 8 + format.size + (format.size and 1) + 8 + keptBytes)
                out.write("WAVEfmt ".toByteArray(Charsets.US_ASCII))
                word(format.size.toLong())
                out.write(format)
                if (format.size and 1 == 1) out.write(0)
                out.write("data".toByteArray(Charsets.US_ASCII))
                word(keptBytes)
                val buffer = ByteArray(256 * 1024 / blockAlign * blockAlign)
                for ((from, to) in ranges) {
                    raf.seek(dataStart + from * blockAlign)
                    var left = (to - from) * blockAlign
                    while (left > 0) {
                        if (!isActive()) throw kotlinx.coroutines.CancellationException()
                        val n = raf.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                        if (n <= 0) break
                        out.write(buffer, 0, n)
                        left -= n
                    }
                }
            }
            return true
        }
    }

    private fun le32(b: ByteArray, at: Int): Long =
        ((b[at].toLong() and 0xFF) or ((b[at + 1].toLong() and 0xFF) shl 8) or ((b[at + 2].toLong() and 0xFF) shl 16) or ((b[at + 3].toLong() and 0xFF) shl 24))
}
