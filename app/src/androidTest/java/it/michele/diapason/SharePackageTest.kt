package it.michele.diapason

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.michele.diapason.audio.recorder.FlacEncoder
import it.michele.diapason.library.LibraryChoice
import it.michele.diapason.library.LibraryRepository
import it.michele.diapason.library.ShareChoice
import it.michele.diapason.library.SharePackages
import it.michele.diapason.library.SingingScore
import it.michele.diapason.library.Song
import it.michele.diapason.library.SongDocument
import it.michele.diapason.library.Take
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/**
 * Two people, two separate test libraries (the user's own library is never touched): a song
 * with a take and a PDF goes from Michele to Marco and back.
 */
@RunWith(AndroidJUnit4::class)
class SharePackageTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val base = File(context.cacheDir, "share-test").also { it.deleteRecursively() }

    @After
    fun cleanUp() {
        base.deleteRecursively()
    }

    private suspend fun library(name: String): LibraryRepository {
        val repo = LibraryRepository.forTests(context, File(base, name))
        while (!repo.loaded.value) delay(10)
        return repo
    }

    private fun tone(file: File, seconds: Int, hz: Double) {
        val rate = 44_100
        val encoder = FlacEncoder(file, rate, 1, 16)
        encoder.write(FloatArray(rate * seconds) { (0.3 * sin(2 * PI * hz * it / rate)).toFloat() }, rate * seconds)
        encoder.close()
    }

    private suspend fun addTake(repo: LibraryRepository, songId: String, name: String, hz: Double): Take {
        val file = File(repo.takesDir, "${LibraryRepository.newId()}.flac")
        tone(file, 2, hz)
        val take = Take(
            id = LibraryRepository.newId(), name = name, fileName = file.name, createdAt = System.currentTimeMillis(),
            durationMs = 2_000, withBase = true, songPositionMs = 1_000,
            score = SingingScore(81, 95, 12, version = SingingScore.VERSION),
        )
        repo.updateSong(songId) { it.copy(takes = it.takes + take) }
        return take
    }

    private fun everything(song: Song) = ShareChoice(song.takes.map { it.id }.toSet(), documents = true, base = true, stems = false, loopsAndNotes = true)

    @Test
    fun aSongGoesToAFriendAndTheFriendsTakeComesBack() = runBlocking<Unit> {
        val michele = library("michele")
        val marco = library("marco")
        val micheleShares = SharePackages(context, michele)
        val marcoShares = SharePackages(context, marco)

        // Michele's song, with a take and a PDF.
        val audio = File(michele.audioDir, "song.flac").also { tone(it, 6, 220.0) }
        val pdf = File(michele.documentsDir, "doc.pdf").also { it.writeText("%PDF-1.4 chords") }
        val song = Song(
            id = "s1", title = "Black and White", artist = "Etherphonics", fileName = audio.name,
            durationMs = 6_000, addedAt = 1, notes = "Attento al ritornello",
            documents = listOf(SongDocument("d1", "Accordi", pdf.name, isPdf = true, addedAt = 1)),
        )
        michele.edit { it.copy(songs = listOf(song)) }
        addTake(michele, "s1", "Presa 1", 330.0)

        // To Marco, who has nothing: a new song with the take (signed) and the PDF.
        val toMarco = micheleShares.exportSong(michele.library.value.song("s1")!!, everything(michele.library.value.song("s1")!!), "Michele")
        assertTrue(marcoShares.inspect(Uri.fromFile(toMarco))!!.song!!.takes.size == 1)
        val first = marcoShares.import(Uri.fromFile(toMarco))
        assertTrue(first.newSong)
        assertEquals(1, first.takes)
        assertEquals(1, first.documents)
        val marcoSong = marco.library.value.songs.single()
        assertEquals("Black and White", marcoSong.title)
        assertEquals("Presa 1 · Michele", marcoSong.takes.single().label)
        assertEquals(81, marcoSong.takes.single().score?.score)
        assertEquals("Attento al ritornello", marcoSong.notes)
        assertTrue(marco.takeFile(marcoSong.takes.single()).exists())

        // The same package again adds nothing.
        val again = marcoShares.import(Uri.fromFile(toMarco))
        assertEquals(0, again.takes)
        assertEquals(0, again.documents)
        assertEquals(1, marco.library.value.songs.size)

        // Marco sings too and sends everything back, without the base (Michele has the file).
        addTake(marco, marcoSong.id, "Presa 1", 440.0)
        val updated = marco.library.value.song(marcoSong.id)!!
        val toMichele = marcoShares.exportSong(updated, everything(updated).copy(base = false), "Marco")
        val back = micheleShares.import(Uri.fromFile(toMichele))
        assertEquals("s1", back.songId) // recognised as the same song
        assertEquals(1, back.takes) // only Marco's take; Michele's own is already there
        assertEquals(0, back.documents) // same PDF, not duplicated
        val labels = michele.library.value.song("s1")!!.takes.map { it.label }.toSet()
        assertEquals(setOf("Presa 1", "Presa 1 · Marco"), labels)
        assertEquals(1, michele.library.value.songs.size)
    }

    @Test
    fun aWholeLibraryArrivesOrganisedLikeTheOriginal() = runBlocking<Unit> {
        val michele = library("michele3")
        val marco = library("marco3")
        fun song(id: String, title: String, seconds: Int, hz: Double, docs: List<SongDocument> = emptyList()): Song {
            val audio = File(michele.audioDir, "$id.flac").also { tone(it, seconds, hz) }
            return Song(id = id, title = title, fileName = audio.name, durationMs = seconds * 1000L, addedAt = 1, date = 1000L * seconds, documents = docs)
        }
        val pdf = File(michele.documentsDir, "bw.pdf").also { it.writeText("%PDF-1.4 B&W") }
        val songs = listOf(
            song("a", "Black and White", 3, 220.0, listOf(SongDocument("d", "Accordi", pdf.name, isPdf = true, addedAt = 1))),
            song("b", "Black and White", 4, 247.0), // another version: shows the same PDF
            song("c", "Esercizio 1 · Donna", 2, 262.0),
            song("d", "Esercizio 1 · Uomo", 2, 131.0),
        )
        michele.edit { it.copy(songs = songs) }
        val women = michele.createFolder("Esercizi - Donna")
        val men = michele.createFolder("Esercizi - Uomo")
        michele.addSongsToFolder(women, listOf("c"))
        michele.addSongsToFolder(men, listOf("d"))

        val pack = SharePackages(context, michele).exportLibrary(LibraryChoice.everything(michele.library.value), sender = "Michele", title = "Libreria · Michele")
        val manifest = SharePackages(context, marco).inspect(Uri.fromFile(pack))!!
        assertEquals(4, manifest.songs.size)
        assertEquals(1, manifest.songs.sumOf { it.documents.size }) // the shared PDF once
        var lastProgress = 0 to 0
        val result = SharePackages(context, marco).import(Uri.fromFile(pack)) { done, total -> lastProgress = done to total }
        assertEquals(4, result.songs)
        assertEquals(2, result.folders)
        assertEquals(manifest.fileCount, lastProgress.second)
        val lib = marco.library.value
        assertEquals(setOf("Esercizi - Donna", "Esercizi - Uomo"), lib.folders.map { it.name }.toSet())
        assertEquals(listOf("Esercizio 1 · Donna"), lib.folders.first { it.name == "Esercizi - Donna" }.songIds.map { lib.song(it)!!.title })
        val versions = lib.songsTitled("Black and White")
        assertEquals(2, versions.size)
        assertTrue(versions.all { lib.documentsFor(it).size == 1 }) // both versions show the PDF
        assertTrue(lib.songs.all { marco.songFile(it).exists() })

        // Sent again (e.g. after adding songs): nothing is duplicated.
        val again = SharePackages(context, marco).import(Uri.fromFile(pack))
        assertEquals(0, again.songs)
        assertEquals(4, marco.library.value.songs.size)
        assertEquals(2, marco.library.value.folders.size)
    }

    @Test
    fun onlyTheChosenFoldersWithoutTakes() = runBlocking<Unit> {
        val michele = library("michele4")
        val marco = library("marco4")
        val songs = listOf("c" to 262.0, "d" to 131.0, "e" to 196.0).map { (id, hz) ->
            val audio = File(michele.audioDir, "$id.flac").also { tone(it, 2, hz) }
            Song(id = id, title = "Esercizio $id", fileName = audio.name, durationMs = 2_000, addedAt = 1)
        }
        michele.edit { it.copy(songs = songs) }
        val exercises = michele.createFolder("Esercizi")
        michele.addSongsToFolder(exercises, listOf("c"))
        michele.addSongsToFolder(michele.createFolder("Prove"), listOf("d"))
        addTake(michele, "c", "Presa 1", 262.0)

        val choice = LibraryChoice(setOf(exercises), unfiled = false, takes = false, recordings = false, stems = false)
        val pack = SharePackages(context, michele).exportLibrary(choice, sender = "Michele", title = "Esercizi · Michele")
        val manifest = SharePackages(context, marco).inspect(Uri.fromFile(pack))!!
        assertEquals(listOf("Esercizio c"), manifest.songs.map { it.title })
        assertTrue(manifest.songs.all { it.takes.isEmpty() })
        val result = SharePackages(context, marco).import(Uri.fromFile(pack))
        assertEquals(1, result.songs)
        assertEquals(0, result.takes)
        assertEquals(listOf("Esercizi"), marco.library.value.folders.map { it.name })
    }

    @Test
    fun withoutTheBaseTakesBecomeRecordings() = runBlocking<Unit> {
        val michele = library("michele2")
        val newFriend = library("friend2")
        val audio = File(michele.audioDir, "song.flac").also { tone(it, 4, 196.0) }
        michele.edit { it.copy(songs = listOf(Song(id = "s2", title = "Creep", fileName = audio.name, durationMs = 4_000, addedAt = 1))) }
        addTake(michele, "s2", "Presa 1", 262.0)
        val song = michele.library.value.song("s2")!!
        val pack = SharePackages(context, michele).exportSong(song, everything(song).copy(base = false), "Michele")
        val result = SharePackages(context, newFriend).import(Uri.fromFile(pack))
        assertEquals(1, result.takesAsRecordings)
        assertTrue(newFriend.library.value.songs.isEmpty())
        val rec = newFriend.library.value.recordings.single()
        assertEquals("Creep", rec.title)
        assertEquals("Michele", rec.sharedBy)
        assertTrue(newFriend.recordingFile(rec).exists())
    }
}
