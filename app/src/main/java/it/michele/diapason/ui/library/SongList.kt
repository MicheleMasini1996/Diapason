package it.michele.diapason.ui.library

import androidx.annotation.StringRes
import it.michele.diapason.R
import it.michele.diapason.library.Folder
import it.michele.diapason.library.Library
import it.michele.diapason.library.Song
import it.michele.diapason.library.day
import it.michele.diapason.library.recentFirst
import it.michele.diapason.library.versionsOf

/*
 * What the lists of songs show: one row for each song, whatever the number of its versions
 * (files with the same title, see [Library.groupOf]).
 */

enum class SortOrder(@StringRes val label: Int) {
    RECENT(R.string.library_sort_recent),
    TITLE(R.string.library_sort_title),
    ADDED(R.string.library_sort_added),
}

/** What a song can be asked to have, to be in the list. */
enum class SongFilter(@StringRes val label: Int, val has: (Song) -> Boolean) {
    LOOPS(R.string.library_filter_loops, { it.loops.isNotEmpty() }),
    TAKES(R.string.library_filter_takes, { it.takes.isNotEmpty() }),
    STEMS(R.string.library_filter_stems, { it.stemsFileName != null }),
}

/** One song of a list, with all its versions, newest first. */
data class SongGroup(
    val key: String,
    val title: String,
    val versions: List<Song>,
    /** The versions that answer the search and the filters. */
    val found: List<Song> = versions,
) {
    /**
     * The version a tap opens, whose artist, length and day are in the row: the one in the player
     * ([playing]), else the one used last. The others are chosen on the song's page.
     */
    fun shown(playing: String?): Song = found.firstOrNull { it.id == playing } ?: found.minWith(recentFirst)
}

/** The songs to show, with what was asked to get them. */
data class SongList(val query: String, val filters: Set<SongFilter>, val sort: SortOrder, val groups: List<SongGroup>)

/** A place in a folder: the song put there ([songId]) and all its versions. */
data class FolderEntry(val songId: String, val group: SongGroup)

/**
 * The songs that answer the search and the filters, in order; [titles] compares two titles. A
 * filter is about the song, not about one file: it is enough that one version has what is asked.
 */
fun Library.songList(query: String, filters: Set<SongFilter>, sort: SortOrder, titles: Comparator<in String>): SongList {
    val words = query.trim()
    val groups = songs.groupBy(::groupOf).mapNotNull { (key, versions) -> group(key, versions).narrowed(words, filters) }
    val sorted = when (sort) {
        SortOrder.RECENT -> groups.sortedWith(compareBy(recentFirst) { it.found.minWith(recentFirst) })
        SortOrder.ADDED -> groups.sortedByDescending { g -> g.found.maxOf { it.addedAt } }
        SortOrder.TITLE -> groups.sortedWith(compareBy(titles) { it.title })
    }
    return SongList(query, filters, sort, sorted)
}

/** The places of [folder], each with every version of its song. */
fun Library.entriesOf(folder: Folder): List<FolderEntry> =
    folder.songIds.mapNotNull { id -> song(id)?.let { FolderEntry(id, group(groupOf(it), versionsOf(it))) } }

/** These files of the library as songs, each with those of its versions that are among them. */
fun Library.groupsOf(files: List<Song>): List<SongGroup> = files.groupBy(::groupOf).map { (key, versions) -> group(key, versions) }

/** The name of a song, whichever of its versions [song] is. */
fun Library.titleOf(song: Song): String = nameOf(versionsOf(song))

/** Its own title for a song with one version, however it is written; else what its versions share. */
private fun Library.nameOf(versions: List<Song>): String = versions.singleOrNull()?.title ?: groupTitle(versions)

private fun Library.group(key: String, versions: List<Song>): SongGroup {
    val newestFirst = versions.sortedByDescending { it.day }
    return SongGroup(key, nameOf(newestFirst), newestFirst)
}

/** The song with the versions found, or null when it does not answer the search or a filter. */
private fun SongGroup.narrowed(words: String, filters: Set<SongFilter>): SongGroup? {
    val answering = if (title.contains(words, ignoreCase = true)) versions else versions.filter { it.answers(words) }
    if (answering.isEmpty() || !filters.all { versions.any(it.has) }) return null
    // A tap opens a version with what was asked for, if there is one with all of it.
    return copy(found = answering.filter { version -> filters.all { it.has(version) } }.ifEmpty { answering })
}

private fun Song.answers(words: String): Boolean = listOf(title, artist, notes).any { it.contains(words, ignoreCase = true) }
