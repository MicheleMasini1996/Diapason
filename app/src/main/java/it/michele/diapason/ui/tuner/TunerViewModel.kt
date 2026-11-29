package it.michele.diapason.ui.tuner

import android.app.Application
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import it.michele.diapason.audio.mic.MicPitchSource
import it.michele.diapason.audio.mic.NoiseGate
import it.michele.diapason.audio.mic.PitchReading
import it.michele.diapason.audio.mic.PitchStabilizer
import it.michele.diapason.audio.pitch.NoteMath
import it.michele.diapason.audio.tone.TonePlayer
import it.michele.diapason.data.AppSettings
import it.michele.diapason.data.SettingsRepository
import it.michele.diapason.data.appDataStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch

data class TunerUiState(
    val instrument: Instrument = Instrument.CHROMATIC,
    /** String fixed by the user (index into [Instrument.strings]), or null for automatic selection. */
    val lockedString: Int? = null,
    /** Note being tuned (the target string in instrument mode), or null when nothing is heard. */
    val note: Int? = null,
    /** Distance from [note] in cents (positive = sharp). */
    val cents: Double = 0.0,
    val frequency: Double = Double.NaN,
    /** 1 while the sound lasts, fading to 0 during the short hold after it stops. */
    val alpha: Float = 0f,
    /** Last note shown, kept after the sound stops (reference tone, highlighted string). */
    val lastNote: Int? = null,
    val micError: Boolean = false,
) {
    /** String to highlight and to play with the speaker button (instrument mode only). */
    val referenceString: Int?
        get() = when {
            instrument.isChromatic -> null
            lockedString != null -> lockedString
            else -> instrument.strings.indexOf(note ?: lastNote).takeIf { it >= 0 }
        }

    /** Note played by the speaker button: the string, else the last note, else the reference A. */
    val referenceNote: Int
        get() = referenceString?.let { instrument.strings[it] }
            ?: (note ?: lastNote)?.takeIf { instrument.isChromatic }
            ?: instrument.strings.firstOrNull()
            ?: MIDI_A4
}

/** MIDI number of the reference A (La4). */
const val MIDI_A4 = 69

/**
 * Instruments give very periodic signals: demand a high clarity to reject noise. 0.8 and not
 * higher: a guitar heard by a phone's raw microphone is only 5-15 dB above the room, and at 0.85
 * the needle followed its strings for a quarter less of their ring (owner's guitar, Nov 2026).
 */
const val TUNER_MIN_CLARITY = 0.8

class TunerViewModel(app: Application) : AndroidViewModel(app) {

    private val settingsRepository = SettingsRepository.get(app)
    private val settings: StateFlow<AppSettings> =
        settingsRepository.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    private val source = MicPitchSource(app, MicPitchSource.Config.TUNER)
    private val noiseGate = NoiseGate()
    private val stabilizer = PitchStabilizer(medianSize = 5)
    private val inTuneLatch = InTuneLatch()
    private val tonePlayer = TonePlayer()
    private var listenJob: Job? = null
    private var instrumentChosen = false

    private val _state = MutableStateFlow(TunerUiState())
    val state: StateFlow<TunerUiState> = _state.asStateFlow()

    val tonePlaying: StateFlow<Boolean> = tonePlayer.isPlaying

    private val _inTuneEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Emits once each time the note becomes steadily in tune (for a haptic tick). */
    val inTuneEvents: SharedFlow<Unit> = _inTuneEvents.asSharedFlow()

    init {
        viewModelScope.launch {
            val saved = Instrument.fromName(app.appDataStore.data.first()[INSTRUMENT_KEY])
            // The user may have picked one already while the preferences were loading.
            if (saved != null && !instrumentChosen) applyInstrument(saved)
        }
    }

    /** Starts the microphone; called when the screen becomes visible. */
    fun startListening() {
        val previous = listenJob
        listenJob = viewModelScope.launch {
            // The previous recorder must be fully released before a new one is opened.
            previous?.cancelAndJoin()
            clearReading()
            _state.update { it.copy(micError = false) }
            source.readings()
                .catch { _state.update { it.copy(micError = true) } }
                .collect { onReading(it) }
        }
    }

    /** Stops the microphone (and any reference tone); called when the screen is hidden. */
    fun stopListening() {
        listenJob?.cancel()
        tonePlayer.stop()
        clearReading()
    }

    fun selectInstrument(instrument: Instrument) {
        instrumentChosen = true
        applyInstrument(instrument)
        viewModelScope.launch {
            getApplication<Application>().appDataStore.edit { it[INSTRUMENT_KEY] = instrument.name }
        }
    }

    /** Tapping a string fixes it as the target; tapping it again returns to automatic selection. */
    fun toggleString(index: Int) {
        val state = _state.updateAndGet { it.copy(lockedString = if (it.lockedString == index) null else index) }
        stabilizer.targets = tunerTargets(state.instrument, state.lockedString)
        inTuneLatch.reset()
    }

    fun setReferencePitch(hz: Double) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(a4 = hz.coerceIn(ReferencePitch.MIN, ReferencePitch.MAX)) }
        }
    }

    /** Plays the reference note, or stops it if it is already playing. */
    fun toggleReferenceTone() {
        if (tonePlayer.isPlaying.value) {
            tonePlayer.stop()
        } else {
            val note = _state.value.referenceNote
            tonePlayer.play(NoteMath.midiToFrequency(note.toDouble(), settings.value.a4), REFERENCE_TONE_MS)
        }
    }

    private fun applyInstrument(instrument: Instrument) {
        _state.update { it.copy(instrument = instrument, lockedString = null, lastNote = null, note = null, alpha = 0f) }
        stabilizer.targets = tunerTargets(instrument, locked = null)
        inTuneLatch.reset()
    }

    private fun onReading(reading: PitchReading) {
        val s = settings.value
        // Every reading goes to the gate, which learns the room's noise from those without a note.
        val loudEnough = noiseGate.passes(reading, s.micMarginDb.toDouble())
        val midi = if (loudEnough && reading.hasClearPitch(TUNER_MIN_CLARITY)) {
            NoteMath.frequencyToMidi(reading.frequency, s.a4)
        } else {
            Double.NaN
        }
        val pitch = stabilizer.push(midi, reading.timeNanos)
        if (!pitch.hasNote) {
            inTuneLatch.reset()
            _state.update { it.copy(note = null, alpha = 0f) }
            return
        }
        if (pitch.isSounding && inTuneLatch.update(pitch.note, pitch.cents, s.tunerToleranceCents, reading.timeNanos)) {
            _inTuneEvents.tryEmit(Unit)
        }
        _state.update {
            it.copy(
                note = pitch.note,
                lastNote = pitch.note,
                cents = pitch.cents,
                frequency = NoteMath.midiToFrequency(pitch.displayMidi, s.a4),
                alpha = pitch.alpha,
            )
        }
    }

    private fun clearReading() {
        noiseGate.reset()
        stabilizer.reset()
        inTuneLatch.reset()
        _state.update { it.copy(note = null, alpha = 0f) }
    }

    override fun onCleared() {
        tonePlayer.release()
    }

    private companion object {
        const val REFERENCE_TONE_MS = 2000
        val INSTRUMENT_KEY = stringPreferencesKey("tuner_instrument")
    }
}
