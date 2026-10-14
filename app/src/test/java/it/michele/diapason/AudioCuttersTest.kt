package it.michele.diapason

import it.michele.diapason.audio.edit.FlacCutter
import it.michele.diapason.audio.edit.Mp3Cutter
import it.michele.diapason.audio.edit.WavCutter
import it.michele.diapason.audio.mic.PitchTrack
import it.michele.diapason.audio.recorder.FlacEncoder
import it.michele.diapason.audio.recorder.FlacReader
import it.michele.diapason.library.TrimRange
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random

/** Cutting files for good: only the kept parts come out, unchanged. */
class AudioCuttersTest {

    private fun temp(ext: String) = File.createTempFile("cut", ".$ext").apply { deleteOnExit() }

    // --- FLAC: every kept sample identical ---

    @Test
    fun flacKeepsExactlyTheKeptSamples() {
        val rate = 44_100
        val frames = rate * 6
        val random = Random(3)
        val input = FloatArray(frames * 2) { (random.nextFloat() * 2 - 1) * 0.8f }
        val source = temp("flac")
        FlacEncoder(source, rate, 2, 24).apply { write(input, frames); close() }
        val original = readFlac(source)

        val kept = listOf(TrimRange(500, 1_250), TrimRange(3_000, 4_000), TrimRange(5_500, 6_000))
        val target = temp("flac")
        assertTrue(FlacCutter.cut(source, kept, target))

        val expected = kept.flatMap { k ->
            val from = (k.startMs * rate / 1000).toInt()
            val to = (k.endMs * rate / 1000).toInt()
            (from until to).flatMap { i -> listOf(original[i * 2], original[i * 2 + 1]) }
        }.toIntArray()
        assertArrayEquals(expected, readFlac(target))
    }

    private fun readFlac(file: File): IntArray = FlacReader(file).use { flac ->
        val out = ArrayList<Int>()
        while (true) {
            val n = flac.readFrame()
            if (n == 0) break
            for (i in 0 until n) for (c in 0 until flac.channels) out.add(flac.samples[c][i])
        }
        out.toIntArray()
    }

    // --- WAV: the bytes of the kept parts ---

    @Test
    fun wavCopiesTheKeptBytes() {
        val rate = 8_000
        val frames = rate * 3
        val pcm = ShortArray(frames) { (it % 30_000).toShort() }
        val source = temp("wav")
        source.writeBytes(wav(pcm, rate))
        val target = temp("wav")
        assertTrue(WavCutter.cut(source, listOf(TrimRange(1_000, 1_500), TrimRange(2_000, 3_000)), target))

        val bytes = target.readBytes()
        val data = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val got = ShortArray(data.remaining()).also { data.get(it) }
        val expected = (8_000 until 12_000).map { pcm[it] } + (16_000 until 24_000).map { pcm[it] }
        assertArrayEquals(expected.toShortArray(), got)
        assertEquals(bytes.size - 8, ByteBuffer.wrap(bytes, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int)
    }

    private fun wav(pcm: ShortArray, rate: Int): ByteArray {
        val b = ByteBuffer.allocate(44 + pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + pcm.size * 2).put("WAVEfmt ".toByteArray())
        b.putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(pcm.size * 2)
        pcm.forEach { b.putShort(it) }
        return b.array()
    }

    // --- MP3: whole frames, tags kept, Xing/Info header updated ---

    /** MPEG-1 Layer III, 128 kbit/s, 44.1 kHz, stereo: 417-byte frames of 1152 samples. */
    private val header = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00)
    private val frameLength = 417

    private fun frame(fill: Int) = ByteArray(frameLength) { if (it < 4) header[it] else fill.toByte() }

    private fun infoFrame(frames: Int, bytes: Int): ByteArray {
        val f = ByteArray(frameLength)
        header.copyInto(f)
        val b = ByteBuffer.wrap(f)
        b.position(36)
        b.put("Info".toByteArray()).putInt(0x0F).putInt(frames).putInt(bytes)
        b.put(ByteArray(100) { (it * 2).toByte() }).putInt(57)
        b.put("LAME3.100".toByteArray())
        b.position(156 + 21)
        b.put(byteArrayOf(0x24, 0x00, 0x7B)) // delay 576, padding 123
        return f
    }

    @Test
    fun mp3KeepsWholeFramesAndUpdatesTheInfoHeader() {
        val count = 200 // about 5.2 s
        val id3 = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0, 0, 0, 0, 20) + ByteArray(20) { 7 }
        val id3v1 = "TAG".toByteArray() + ByteArray(125) { 1 }
        val out = ByteArrayOutputStream()
        out.write(id3)
        out.write(infoFrame(count, (count + 1) * frameLength))
        for (i in 0 until count) out.write(frame(i))
        out.write(id3v1)
        val source = temp("mp3")
        source.writeBytes(out.toByteArray())

        val msPerFrame = 1152 * 1000.0 / 44_100
        val kept = listOf(TrimRange(1_000, 2_000), TrimRange(4_000, 6_000))
        val target = temp("mp3")
        assertTrue(Mp3Cutter.cut(source, kept, target))

        val expected = (0 until count).filter { i -> val mid = (i + 0.5) * msPerFrame; kept.any { mid >= it.startMs && mid < it.endMs } }
        val result = target.readBytes()
        assertArrayEquals(id3, result.copyOfRange(0, id3.size))
        assertArrayEquals(id3v1, result.copyOfRange(result.size - 128, result.size))
        val info = result.copyOfRange(id3.size, id3.size + frameLength)
        val ib = ByteBuffer.wrap(info)
        assertEquals("Info", String(info, 36, 4))
        assertEquals(expected.size, ib.getInt(44))
        assertEquals((expected.size + 1) * frameLength, ib.getInt(48))
        // The start was cut: no encoder delay any more; the end was kept: same padding.
        assertEquals(0, ((info[177].toInt() and 0xFF) shl 4) or ((info[178].toInt() and 0xFF) shr 4))
        assertEquals(123, ((info[178].toInt() and 0x0F) shl 8) or (info[179].toInt() and 0xFF))
        assertEquals(Mp3Cutter.crc16(info, 190), ((info[190].toInt() and 0xFF) shl 8) or (info[191].toInt() and 0xFF))
        // Then exactly the kept frames, in order.
        val frames = (0 until expected.size).map { k -> result[id3.size + frameLength * (k + 1) + 4].toInt() and 0xFF }
        assertEquals(expected.map { it and 0xFF }, frames)
        assertEquals(id3.size + frameLength * (expected.size + 1) + 128, result.size)
    }

    @Test
    fun lameChecksumIsCrc16Arc() {
        assertEquals(0xBB3D, Mp3Cutter.crc16("123456789".toByteArray(), 9))
    }

    /** A real VBR file from LAME (via ffmpeg, when installed): ffmpeg reads the cut file cleanly. */
    @Test
    fun realVbrMp3IsCutAndStillReadable() {
        val ffmpeg = listOf("/usr/bin/ffmpeg", "/usr/local/bin/ffmpeg").firstOrNull { File(it).canExecute() }
        org.junit.Assume.assumeTrue(ffmpeg != null)
        val source = temp("mp3")
        run(ffmpeg!!, "-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=20", "-metadata", "title=Prova", "-c:a", "libmp3lame", "-q:a", "4", source.path)
        val target = temp("mp3")
        assertTrue(Mp3Cutter.cut(source, listOf(TrimRange(2_000, 6_000), TrimRange(10_000, 15_500)), target))
        val probe = run(ffmpeg.replace("ffmpeg", "ffprobe"), "-v", "error", "-show_entries", "format=duration:format_tags=title", "-of", "default=nw=1", target.path)
        val duration = Regex("duration=([0-9.]+)").find(probe)!!.groupValues[1].toDouble()
        assertEquals(9.5, duration, 0.1)
        assertTrue(probe, "TAG:title=Prova" in probe)
        // Decoding the whole file gives no errors.
        assertEquals("", run(ffmpeg, "-v", "error", "-i", target.path, "-f", "null", "-").trim())
    }

    private fun run(vararg command: String): String {
        val p = ProcessBuilder(*command).redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().readText()
        p.waitFor()
        return text
    }

    // --- notes saved with a recording ---

    @Test
    fun pitchTrackKeepsTheKeptNotes() {
        val track = PitchTrack(0.01, FloatArray(1_000) { it.toFloat() })
        val cut = track.cut(listOf(TrimRange(0, 100), TrimRange(5_000, 5_050)))
        assertArrayEquals((0 until 10).map { it.toFloat() }.toFloatArray() + (500 until 505).map { it.toFloat() }.toFloatArray(), cut.hz, 0f)
    }
}
