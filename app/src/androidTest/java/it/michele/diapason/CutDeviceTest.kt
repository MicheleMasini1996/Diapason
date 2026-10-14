package it.michele.diapason

import android.media.MediaExtractor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.michele.diapason.audio.edit.AudioCutter
import it.michele.diapason.audio.recorder.AudioFileWriter
import it.michele.diapason.audio.recorder.FlacEncoder
import it.michele.diapason.audio.recorder.FlacReader
import it.michele.diapason.audio.recorder.RecordingFormat
import it.michele.diapason.library.LibraryCutter
import it.michele.diapason.library.LibraryRepository
import it.michele.diapason.library.SavedLoop
import it.michele.diapason.library.Song
import it.michele.diapason.library.Take
import it.michele.diapason.library.TrimRange
import it.michele.diapason.ui.components.OutgoingAudio
import it.michele.diapason.ui.components.prepareAudio
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/**
 * Cutting for good with the phone's own media tools (M4A, other formats), files made ready to
 * send, and a whole song cut in a test library (the user's own library is never touched).
 */
@RunWith(AndroidJUnit4::class)
class CutDeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val base = File(context.cacheDir, "cut-test").also { it.deleteRecursively(); it.mkdirs() }

    @After
    fun cleanUp() {
        base.deleteRecursively()
    }

    private fun tone(seconds: Int, rate: Int, channels: Int = 1) =
        FloatArray(rate * seconds * channels) { (0.3 * sin(2 * PI * 440.0 * (it / channels) / rate)).toFloat() }

    /** The real length: where the last frame starts. */
    private fun durationMs(file: File): Long {
        val extractor = MediaExtractor().apply { setDataSource(file.path) }
        extractor.selectTrack(0)
        var last = 0L
        while (extractor.sampleTime >= 0) {
            last = extractor.sampleTime
            extractor.advance()
        }
        extractor.release()
        return last / 1000
    }

    @Test
    fun m4aIsCutWithoutCodingItAgain() = runBlocking {
        val rate = 48_000
        val source = File(base, "take.m4a")
        AudioFileWriter.create(RecordingFormat.M4A, source, rate, 2).apply { write(tone(6, rate, 2), rate * 6); close() }
        val cut = AudioCutter.cut(source, listOf(TrimRange(1_000, 2_500), TrimRange(4_000, 5_000)), File(base, "cut"))
        assertEquals("m4a", cut.extension)
        // 2.5 s kept; the last frame starts up to one frame (21 ms) before the end.
        assertEquals(2_500.0, durationMs(cut).toDouble(), 60.0)
    }

    @Test
    fun otherFormatsBecomeFlac() = runBlocking {
        // A WAV with an unknown extension goes through the phone's decoder.
        val rate = 44_100
        val pcm = tone(4, rate)
        val source = File(base, "tone.weird")
        val b = ByteBuffer.allocate(44 + pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + pcm.size * 2).put("WAVEfmt ".toByteArray())
        b.putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(pcm.size * 2)
        pcm.forEach { b.putShort((it * 32767).toInt().toShort()) }
        source.writeBytes(b.array())
        val cut = AudioCutter.cut(source, listOf(TrimRange(500, 1_500), TrimRange(3_000, 4_000)), File(base, "out"))
        assertEquals("flac", cut.extension)
        FlacReader(cut).use { assertEquals(rate * 2L, it.totalSamples) }
    }

    @Test
    fun filesToSendGetReadableNames() = runBlocking {
        val source = File(base, "1234-abcd.flac")
        FlacEncoder(source, 44_100, 1, 16).apply { write(tone(2, 44_100), 88_200); close() }
        val files = prepareAudio(
            context,
            listOf(
                OutgoingAudio(source, "Black and White"),
                OutgoingAudio(source, "Black and White"),
                OutgoingAudio(source, "Once upon a love", removed = listOf(TrimRange(0, 1_000)), durationMs = 2_000),
            ),
        )
        assertEquals(listOf("Black and White.flac", "Black and White (2).flac", "Once upon a love.flac"), files.map { it.name })
        assertArrayEquals(source.readBytes(), files[0].readBytes())
        FlacReader(files[2]).use { assertEquals(44_100L, it.totalSamples) }
    }

    @Test
    fun aSongCutForGoodKeepsLoopsAndTakesInTime() = runBlocking {
        val repo = LibraryRepository.forTests(context, File(base, "library"))
        while (!repo.loaded.value) delay(10)
        val rate = 44_100
        val songFile = File(repo.audioDir, "song.flac")
        FlacEncoder(songFile, rate, 1, 16).apply { write(tone(10, rate), rate * 10); close() }
        val takeFile = File(repo.takesDir, "take.flac")
        FlacEncoder(takeFile, rate, 1, 16).apply { write(tone(5, rate), rate * 5); close() }
        val take = Take(id = "t", name = "Take 1", fileName = takeFile.name, createdAt = 1, durationMs = 5_000, withBase = true, songPositionMs = 3_000, syncOffsetMs = 150)
        val song = Song(
            id = "s", title = "Song", fileName = songFile.name, durationMs = 10_000, addedAt = 1,
            loops = listOf(SavedLoop("a", "Verse", 2_500, 4_000), SavedLoop("b", "Chorus", 6_500, 8_000), SavedLoop("c", "Talk", 500, 1_500)),
            takes = listOf(take),
        )
        repo.edit { it.copy(songs = listOf(song)) }

        val cut = LibraryCutter(repo).cutSong("s", listOf(TrimRange(0, 2_000), TrimRange(6_000, 7_000)), 10_000)

        assertEquals(7_000, cut.durationMs)
        FlacReader(repo.songFile(cut)).use { assertEquals(rate * 7L, it.totalSamples) }
        assertTrue(!songFile.exists())
        // Loops move back; one inside the removed talk is gone.
        assertEquals(listOf(500L to 2_000L, 4_000L to 5_000L), cut.loops.map { it.startMs to it.endMs })
        // The take loses the second it was sung over the removed piece, and starts 2 s earlier.
        val t = cut.takes.single()
        assertEquals(4_000, t.durationMs)
        assertEquals(1_000, t.songPositionMs)
        FlacReader(repo.takeFile(t)).use { assertEquals(rate * 4L, it.totalSamples) }
    }
}
