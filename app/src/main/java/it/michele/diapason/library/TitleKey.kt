package it.michele.diapason.library

import java.text.Normalizer

/**
 * The "core" of a song title, used to recognise versions of the same song:
 * "Karma Police - Instrumental", "karma police (live)" and "23062026-Karma-Police-senza-voce-v4"
 * all give "karmapolice". Case, accents, spaces and punctuation are ignored; words describing
 * the version (instrumental, base, senza voce, v4…) are dropped only at the end of the title,
 * dates and track numbers only at the start, so a word inside the real title is never lost.
 */
fun titleKey(title: String): String {
    var text = Normalizer.normalize(title, Normalizer.Form.NFD)
        .replace(COMBINING_MARKS, "")
        .lowercase()
    text = text.replace(BRACKETS, " ")
        .replace(FEATURING, " ")
        .replace(DATE, " ")
        .replace(TRACK_NUMBER, "")
    val words = text.split(SEPARATORS).filter { it.isNotEmpty() }.toMutableList()
    // Keep at least one word: a title made only of "version" words is compared as it is.
    while (words.size > 1 && isDateNumber(words.first())) words.removeAt(0)
    while (words.size > 1 && isVersionWord(words.last())) words.removeAt(words.lastIndex)
    return words.joinToString("")
}

/**
 * A tidy title to show or suggest: "23062026-Once-upon-a-love-full-band-senza-voce" gives
 * "Once upon a love", "Karma Police - Instrumental" gives "Karma Police". Same rules as [titleKey],
 * but keeping the original letters.
 */
fun cleanTitle(title: String): String {
    val text = title.replace(BRACKETS, " ")
        .replace(FEATURING_ANY_CASE, " ")
        .replace(DATE, " ")
        .replace(TRACK_NUMBER, "")
        .trim()
    val words = WORD.findAll(text).toList()
    if (words.isEmpty()) return title.trim()
    var first = 0
    var last = words.lastIndex
    while (first < last && isDateNumber(plain(words[first].value))) first++
    while (last > first && plain(words[last].value).let { it.isEmpty() || isVersionWord(it) }) last--
    val core = text.substring(words[first].range.first, words[last].range.last + 1)
    // File names use dashes or underscores instead of spaces.
    return if (' ' in text) core else core.replace(FILE_NAME_SEPARATORS, " ")
}

/** " - ", " – ", " — " with spaces around: in "Black and White - bridge" a part follows. */
private val PART = Regex("\\s+[-–—]\\s+")

/**
 * The group of versions a title belongs to: usually its [titleKey], but "Black and White -
 * bridge" joins "Black and White" when a title with that key exists ([mainKeys]: the keys of
 * the titles in the library). Only then, so "Radiohead - Creep" is not taken for a part of a
 * song called "Radiohead".
 */
fun groupKey(title: String, mainKeys: Set<String>): String {
    val whole = titleKey(title)
    return partSplit(title, mainKeys, whole)?.first ?: whole
}

/** The main title of a part ("Black and White" for "Black and White - bridge"), else [title]. */
fun mainTitle(title: String, mainKeys: Set<String>): String =
    partSplit(title, mainKeys)?.let { title.substring(0, it.third).trim() } ?: title

/** (key of the main title, the part, where the separator starts) when [title] is a part of an existing title. */
private fun partSplit(title: String, mainKeys: Set<String>, whole: String = titleKey(title)): Triple<String, String, Int>? {
    for (m in PART.findAll(title)) {
        val key = titleKey(title.substring(0, m.range.first))
        if (key.isNotEmpty() && key != whole && key in mainKeys) return Triple(key, title.substring(m.range.last + 1).trim(), m.range.first)
    }
    return null
}

/**
 * What tells a version apart, shown after its date: "bridge" for "Black and White - bridge",
 * "full band" for "23062026-Black-and-White-full-band", "live" for "Creep (live)". Null if the
 * title says nothing more than the song's name.
 */
fun versionPart(title: String, mainKeys: Set<String>): String? {
    partSplit(title, mainKeys)?.let { return it.second.ifBlank { null } }
    val bracketed = BRACKETS.findAll(title).map { it.value.drop(1).dropLast(1).trim() }.toList()
    val text = title.replace(BRACKETS, " ")
        .replace(FEATURING_ANY_CASE, " ")
        .replace(DATE, " ")
        .replace(TRACK_NUMBER, "")
        .trim()
    val words = WORD.findAll(text).toList()
    val tail = ArrayList<String>()
    if (words.isNotEmpty()) {
        var first = 0
        var last = words.lastIndex
        while (first < last && isDateNumber(plain(words[first].value))) first++
        while (last > first && plain(words[last].value).let { it.isEmpty() || isVersionWord(it) }) last--
        for (i in last + 1..words.lastIndex) if (plain(words[i].value).isNotEmpty()) tail += words[i].value
    }
    return (tail + bracketed).filter { it.isNotBlank() }.joinToString(" ").ifBlank { null }
}

/** Lowercase letters and digits only, without accents. */
private fun plain(word: String) = Normalizer.normalize(word, Normalizer.Form.NFD)
    .replace(COMBINING_MARKS, "")
    .lowercase()
    .replace(SEPARATORS, "")

private val COMBINING_MARKS = Regex("\\p{Mn}+")
private val BRACKETS = Regex("\\([^)]*\\)|\\[[^]]*]|\\{[^}]*\\}")
private val FEATURING = Regex("\\b(feat|ft|featuring)\\b.*$")
private val FEATURING_ANY_CASE = Regex(FEATURING.pattern, RegexOption.IGNORE_CASE)
/** 23.06.2026, 2026-06-23, 23_06_26… */
private val DATE = Regex("\\b\\d{1,4}[-_./]\\d{1,2}[-_./]\\d{1,4}\\b")
/** "03 - Song", "3. Song", "03_Song" at the very start (but not "7 Rings"). */
private val TRACK_NUMBER = Regex("^\\s*\\d{1,3}\\s*[-._)]+\\s*")
private val SEPARATORS = Regex("[^\\p{L}\\p{N}]+")
private val WORD = Regex("[^\\s_\\-–—]+")
private val FILE_NAME_SEPARATORS = Regex("[_\\-–—]+")
private val VERSION_NUMBER = Regex("v\\d+|take\\d+|\\d{5,}")
private val YEAR = Regex("(19|20)\\d\\d")

/** 23062026, 230626: a date written without separators. */
private fun isDateNumber(word: String) = word.length >= 5 && word.all { it.isDigit() }

private fun isVersionWord(word: String) =
    word in VERSION_WORDS || VERSION_NUMBER.matches(word) || YEAR.matches(word)

/** Words that describe a version of a song rather than the song (English, Italian, French). */
private val VERSION_WORDS = setOf(
    // English
    "instrumental", "instrumentals", "inst", "karaoke", "backing", "track", "tracks", "playback",
    "minus", "accompaniment", "acoustic", "live", "unplugged", "remaster", "remastered", "remix",
    "mix", "edit", "radio", "version", "ver", "demo", "cover", "original", "full", "band",
    "vocals", "vocal", "voice", "voices", "novocals", "without", "no", "male", "female", "lead",
    "rehearsal", "rep", "practice", "final", "take", "mono", "stereo", "extended", "explicit",
    "clean", "official", "audio", "video", "lyrics", "lyric", "hq", "hd", "only", "click",
    "slow", "slowed", "and", "with",
    // Italian
    "base", "strumentale", "versione", "prova", "prove", "senza", "voce", "voci", "maschile",
    "femminile", "coro", "cori", "con", "acustica", "acustico", "dal", "vivo", "definitiva",
    "nuova", "nuovo", "testo",
    // French
    "instrumentale", "sans", "voix", "chant", "masculine", "masculin", "feminine", "feminin",
    "homme", "femme", "repetition", "accompagnement", "avec", "choeurs", "choeur", "chœurs", "chœur", "direct",
    "en", "officiel", "officielle", "paroles",
)
