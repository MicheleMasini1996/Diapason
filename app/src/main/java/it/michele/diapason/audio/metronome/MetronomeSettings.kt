package it.michele.diapason.audio.metronome

const val MIN_BPM = 20
const val MAX_BPM = 300
const val MAX_BEATS = 12

/** Note values allowed below the line of the time signature. */
val NOTE_VALUES = listOf(2, 4, 8, 16)

/** How one beat of the bar sounds. Tapping a beat dot cycles through these in order. */
enum class BeatAccent {
    ACCENT, NORMAL, MUTED;

    fun next(): BeatAccent = entries[(ordinal + 1) % entries.size]
}

/** Clicks between the beats; [perBeat] counts every click of one beat, the beat included. */
enum class Subdivision(val perBeat: Int) { NONE(1), EIGHTHS(2), TRIPLETS(3), SIXTEENTHS(4) }

enum class ClickSound { CLASSICO, LEGNO, BEEP, CLAVE }

/** "Aumento graduale": every [everyBars] bars the tempo goes up by [stepBpm], until [targetBpm]. */
data class SpeedTrainer(
    val enabled: Boolean = false,
    val stepBpm: Int = 5,
    val everyBars: Int = 4,
    val targetBpm: Int = 140,
) {
    fun normalized() = copy(
        stepBpm = stepBpm.coerceIn(1, 50),
        everyBars = everyBars.coerceIn(1, 64),
        targetBpm = targetBpm.coerceIn(MIN_BPM, MAX_BPM),
    )
}

/** Everything the user can set on the metronome. Saved by [MetronomePrefs]. */
data class MetronomeSettings(
    val bpm: Int = 100,
    val beatsPerBar: Int = 4,
    val noteValue: Int = 4,
    val subdivision: Subdivision = Subdivision.NONE,
    val accents: List<BeatAccent> = defaultAccents(4, 4),
    val sound: ClickSound = ClickSound.CLASSICO,
    /** Slider position 0..1; the engine turns it into a gain with a perceptual curve. */
    val volume: Float = 0.9f,
    val trainer: SpeedTrainer = SpeedTrainer(),
) {
    /** Changes the time signature. The accents go back to the default of the new meter. */
    fun withSignature(beats: Int, value: Int): MetronomeSettings {
        val b = beats.coerceIn(1, MAX_BEATS)
        return copy(beatsPerBar = b, noteValue = value, accents = defaultAccents(b, value))
    }

    fun withAccentCycled(beat: Int): MetronomeSettings =
        copy(accents = accents.mapIndexed { i, a -> if (i == beat) a.next() else a })

    fun toConfig() = MetronomeConfig(bpm.toDouble(), beatsPerBar, subdivision, accents, trainer)
}

/**
 * Default accents: the first beat is strong. Compound meters (6/8, 9/8, 12/8, and the same over
 * 16) are felt in groups of three, so every third beat is strong. A one-beat bar has no accent.
 */
fun defaultAccents(beats: Int, noteValue: Int): List<BeatAccent> {
    val compound = (noteValue == 8 || noteValue == 16) && beats >= 6 && beats % 3 == 0
    return List(beats) { i ->
        val strong = when {
            beats == 1 -> false
            compound -> i % 3 == 0
            else -> i == 0
        }
        if (strong) BeatAccent.ACCENT else BeatAccent.NORMAL
    }
}

/** Italian tempo marking for a tempo, as printed on classic metronomes. */
fun tempoMarking(bpm: Int): String = when {
    bpm < 40 -> "Grave"
    bpm < 60 -> "Largo"
    bpm < 66 -> "Larghetto"
    bpm < 76 -> "Adagio"
    bpm < 108 -> "Andante"
    bpm < 120 -> "Moderato"
    bpm < 156 -> "Allegro"
    bpm < 176 -> "Vivace"
    bpm < 200 -> "Presto"
    else -> "Prestissimo"
}

/** Accent pattern as a short string ("ANNM…") for storage: one letter per beat. */
internal fun encodeAccents(accents: List<BeatAccent>): String =
    accents.joinToString("") { it.name.take(1) }

/** Inverse of [encodeAccents]; falls back to the default pattern if the stored one does not fit. */
internal fun decodeAccents(text: String?, beats: Int, noteValue: Int): List<BeatAccent> {
    val decoded = text?.mapNotNull { c -> BeatAccent.entries.firstOrNull { it.name[0] == c } }
    return if (decoded != null && decoded.size == beats) decoded else defaultAccents(beats, noteValue)
}
