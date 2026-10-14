package it.michele.diapason.library

/*
 * A folder holds one place per song; the folder page shows, under it, every version of that
 * song in the library (versions = same group, see [Library.groupOf]). Versions that end up in a
 * folder together (an older library, a rename, a package from a friend) become one place, at
 * the place of the first.
 */

/** The day of a version, for "newest": its date, or when it was added for old songs. */
internal val Song.day: Long get() = date.takeIf { it > 0 } ?: addedAt

/** The library with each folder holding one place per song. */
fun Library.withMergedFolders(): Library {
    if (folders.none { it.songIds.size > 1 }) return this
    // Ids of songs no longer in the library are left alone.
    fun key(id: String): String = song(id)?.let(::groupOf) ?: id
    var changed = false
    val merged = folders.map { folder ->
        val groups = folder.songIds.groupBy(::key)
        if (groups.values.all { it.size == 1 }) return@map folder
        changed = true
        val ids = groups.values.map { same ->
            // Newest; on the same day, the one added to the folder last.
            same.withIndex().maxWith(compareBy({ song(it.value)?.day ?: 0L }, { it.index })).value
        }
        folder.copy(songIds = ids)
    }
    return if (changed) copy(folders = merged) else this
}

/** Index in [folder] of the place of [song]'s group (itself or another version), or -1. */
fun Library.versionIndex(folder: Folder, song: Song): Int {
    val key = groupOf(song)
    return folder.songIds.indexOfFirst { id -> id == song.id || song(id)?.let { groupOf(it) == key } == true }
}

/** [folder] with [songId] in it: in place of another version of the same song, else at the end. */
fun Library.addedTo(folder: Folder, songId: String): Folder {
    if (songId in folder.songIds) return folder
    val song = song(songId) ?: return folder.copy(songIds = folder.songIds + songId)
    val index = versionIndex(folder, song)
    if (index < 0) return folder.copy(songIds = folder.songIds + songId)
    return folder.copy(songIds = folder.songIds.toMutableList().also { it[index] = songId })
}

/** The other version of [song] that takes its place in folders when it is deleted (newest). */
fun Library.replacementFor(song: Song): Song? =
    songsTitled(song.title).filter { it.id != song.id }.maxByOrNull { it.day }

/** Every version of [song] in the library (itself included), newest first. */
fun Library.versionsOf(song: Song): List<Song> =
    songsTitled(song.title).ifEmpty { listOf(song) }.sortedByDescending { it.day }
