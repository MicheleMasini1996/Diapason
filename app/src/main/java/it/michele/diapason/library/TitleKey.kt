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

private val COMBINING_MARKS = Regex("\\p{Mn}+")
private val BRACKETS = Regex("\\([^)]*\\)|\\[[^]]*]|\\{[^}]*\\}")
private val FEATURING = Regex("\\b(feat|ft|featuring)\\b.*$")
/** 23.06.2026, 2026-06-23, 23_06_26… */
private val DATE = Regex("\\b\\d{1,4}[-_./]\\d{1,2}[-_./]\\d{1,4}\\b")
/** "03 - Song", "3. Song", "03_Song" at the very start (but not "7 Rings"). */
private val TRACK_NUMBER = Regex("^\\s*\\d{1,3}\\s*[-._)]+\\s*")
private val SEPARATORS = Regex("[^\\p{L}\\p{N}]+")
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
