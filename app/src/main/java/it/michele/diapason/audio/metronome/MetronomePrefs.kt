package it.michele.diapason.audio.metronome

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import it.michele.diapason.data.appDataStore
import kotlinx.coroutines.flow.first

/** Saves and restores [MetronomeSettings] in the app's DataStore. */
internal class MetronomePrefs(private val context: Context) {

    suspend fun load(): MetronomeSettings = read(context.appDataStore.data.first())

    suspend fun save(s: MetronomeSettings) {
        context.appDataStore.edit { p ->
            p[BPM] = s.bpm
            p[BEATS] = s.beatsPerBar
            p[NOTE] = s.noteValue
            p[SUB] = s.subdivision.name
            p[ACCENTS] = encodeAccents(s.accents)
            p[SOUND] = s.sound.name
            p[VOLUME] = s.volume
            p[TRAINER_ON] = s.trainer.enabled
            p[TRAINER_STEP] = s.trainer.stepBpm
            p[TRAINER_EVERY] = s.trainer.everyBars
            p[TRAINER_TARGET] = s.trainer.targetBpm
        }
    }

    private fun read(p: Preferences): MetronomeSettings {
        val d = MetronomeSettings()
        val beats = (p[BEATS] ?: d.beatsPerBar).coerceIn(1, MAX_BEATS)
        val note = (p[NOTE] ?: d.noteValue).takeIf { it in NOTE_VALUES } ?: d.noteValue
        return MetronomeSettings(
            bpm = (p[BPM] ?: d.bpm).coerceIn(MIN_BPM, MAX_BPM),
            beatsPerBar = beats,
            noteValue = note,
            subdivision = Subdivision.entries.firstOrNull { it.name == p[SUB] } ?: d.subdivision,
            accents = decodeAccents(p[ACCENTS], beats, note),
            sound = ClickSound.entries.firstOrNull { it.name == p[SOUND] } ?: d.sound,
            volume = (p[VOLUME] ?: d.volume).coerceIn(0f, 1f),
            trainer = SpeedTrainer(
                enabled = p[TRAINER_ON] ?: d.trainer.enabled,
                stepBpm = p[TRAINER_STEP] ?: d.trainer.stepBpm,
                everyBars = p[TRAINER_EVERY] ?: d.trainer.everyBars,
                targetBpm = p[TRAINER_TARGET] ?: d.trainer.targetBpm,
            ).normalized(),
        )
    }

    private companion object {
        val BPM = intPreferencesKey("metronome_bpm")
        val BEATS = intPreferencesKey("metronome_beats")
        val NOTE = intPreferencesKey("metronome_note_value")
        val SUB = stringPreferencesKey("metronome_subdivision")
        val ACCENTS = stringPreferencesKey("metronome_accents")
        val SOUND = stringPreferencesKey("metronome_sound")
        val VOLUME = floatPreferencesKey("metronome_volume")
        val TRAINER_ON = booleanPreferencesKey("metronome_trainer_on")
        val TRAINER_STEP = intPreferencesKey("metronome_trainer_step")
        val TRAINER_EVERY = intPreferencesKey("metronome_trainer_every")
        val TRAINER_TARGET = intPreferencesKey("metronome_trainer_target")
    }
}
