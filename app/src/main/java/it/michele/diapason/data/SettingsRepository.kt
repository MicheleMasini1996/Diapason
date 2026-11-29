package it.michele.diapason.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import it.michele.diapason.audio.pitch.NoteFormat
import it.michele.diapason.audio.pitch.NoteNaming
import it.michele.diapason.audio.recorder.RecordingFormat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** The one preferences file of the app. Feature code may add its own keys to it. */
val Context.appDataStore: DataStore<Preferences> by preferencesDataStore(name = "diapason")

/** User settings shared by several screens. */
data class AppSettings(
    val noteFormat: NoteFormat = NoteFormat(),
    /** Reference pitch of A4 (La) in Hz. */
    val a4: Double = 440.0,
    /** Tuner: within this many cents the note shows as in tune. */
    val tunerToleranceCents: Int = 3,
    /** Voice: within this many cents a sung note counts as in tune. */
    val voiceToleranceCents: Int = 15,
    /**
     * Microphone sensitivity: a sound counts only when it is this many dB louder than the room's
     * background noise (see NoiseGate). Lower = more sensitive.
     */
    val micMarginDb: Int = 6,
    /** Player: R3 high-quality time-stretch engine (true) or R2 lighter engine (false). */
    val highQualityStretch: Boolean = true,
    /** Player: keep the voice timbre when transposing. */
    val preserveFormants: Boolean = false,
    /** Keep the screen on while the tuner, voice and metronome screens, or a running separation, are visible. */
    val keepScreenOn: Boolean = true,
    /** File format of new recordings. */
    val recordingFormat: RecordingFormat = RecordingFormat.FLAC,
    /** Song page: show the notes of the separated voice. */
    val showVoiceNotes: Boolean = true,
    /** The name friends see on what the user shares ("Presa 1 · Michele"). */
    val shareName: String = "",
)

class SettingsRepository private constructor(private val context: Context) {

    val settings: Flow<AppSettings> = context.appDataStore.data.map(::read)

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        context.appDataStore.edit { p ->
            val current = read(p)
            val new = transform(current)
            p[NAMING] = new.noteFormat.naming.name
            p[ACCIDENTALS] = new.noteFormat.accidentals.name
            p[OCTAVES] = new.noteFormat.octaves.name
            p[A4] = new.a4
            p[TUNER_TOL] = new.tunerToleranceCents
            p[VOICE_TOL] = new.voiceToleranceCents
            p[MIC_MARGIN] = new.micMarginDb
            p[HQ_STRETCH] = new.highQualityStretch
            p[FORMANTS] = new.preserveFormants
            p[SCREEN_ON] = new.keepScreenOn
            p[REC_FORMAT] = new.recordingFormat.name
            p[VOICE_NOTES] = new.showVoiceNotes
            p[SHARE_NAME] = new.shareName
        }
    }

    private fun read(p: Preferences): AppSettings {
        val d = AppSettings()
        // Until the user picks, note names follow the language: Do Re Mi in Italian and French, C D E otherwise.
        val language = AppLanguage.effective(context)
        val defaultNaming = if (language == "it" || language == "fr") NoteNaming.SOLFEGE else NoteNaming.LETTERS
        return AppSettings(
            noteFormat = NoteFormat(
                naming = enumOr(p[NAMING], defaultNaming),
                accidentals = enumOr(p[ACCIDENTALS], d.noteFormat.accidentals),
                octaves = enumOr(p[OCTAVES], d.noteFormat.octaves),
                frenchSpelling = language == "fr",
            ),
            a4 = p[A4] ?: d.a4,
            tunerToleranceCents = p[TUNER_TOL] ?: d.tunerToleranceCents,
            voiceToleranceCents = (p[VOICE_TOL] ?: d.voiceToleranceCents).coerceAtLeast(MIN_VOICE_TOLERANCE),
            micMarginDb = p[MIC_MARGIN] ?: d.micMarginDb,
            highQualityStretch = p[HQ_STRETCH] ?: d.highQualityStretch,
            preserveFormants = p[FORMANTS] ?: d.preserveFormants,
            keepScreenOn = p[SCREEN_ON] ?: d.keepScreenOn,
            showVoiceNotes = p[VOICE_NOTES] ?: d.showVoiceNotes,
            shareName = p[SHARE_NAME] ?: d.shareName,
            recordingFormat = enumOr(p[REC_FORMAT], d.recordingFormat),
        )
    }

    companion object {
        /** Finer than this, the colours would show the band's own unevenness, not the singing. */
        const val MIN_VOICE_TOLERANCE = 10

        private val NAMING = stringPreferencesKey("note_naming")
        private val ACCIDENTALS = stringPreferencesKey("note_accidentals")
        private val OCTAVES = stringPreferencesKey("note_octaves")
        private val A4 = doublePreferencesKey("a4")
        private val TUNER_TOL = intPreferencesKey("tuner_tolerance")
        private val VOICE_TOL = intPreferencesKey("voice_tolerance")
        // A new key: the old "mic_gate_db" was a fixed level in dBFS, a different meaning.
        private val MIC_MARGIN = intPreferencesKey("mic_margin_db")
        private val HQ_STRETCH = booleanPreferencesKey("hq_stretch")
        private val FORMANTS = booleanPreferencesKey("preserve_formants")
        private val SCREEN_ON = booleanPreferencesKey("keep_screen_on")
        private val VOICE_NOTES = booleanPreferencesKey("show_voice_notes")
        private val SHARE_NAME = stringPreferencesKey("share_name")
        private val REC_FORMAT = stringPreferencesKey("recording_format")

        private inline fun <reified E : Enum<E>> enumOr(value: String?, default: E): E =
            value?.let { v -> enumValues<E>().firstOrNull { it.name == v } } ?: default

        @Volatile private var instance: SettingsRepository? = null

        fun get(context: Context): SettingsRepository =
            instance ?: synchronized(this) {
                instance ?: SettingsRepository(context.applicationContext).also { instance = it }
            }
    }
}
