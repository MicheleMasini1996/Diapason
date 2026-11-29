package it.michele.diapason.ui.voice

import android.app.Application
import androidx.compose.runtime.mutableLongStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import it.michele.diapason.audio.mic.NoiseGate
import it.michele.diapason.audio.mic.PitchReading
import it.michele.diapason.audio.mic.PitchStabilizer
import it.michele.diapason.audio.pitch.NoteMath
import it.michele.diapason.audio.recorder.RecorderEngine
import it.michele.diapason.audio.tone.TonePlayer
import it.michele.diapason.ui.components.PitchCurve
import it.michele.diapason.data.AppSettings
import it.michele.diapason.data.SettingsRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class VoiceUiState(
    /** Note being sung, or null in silence. */
    val note: Int? = null,
    val cents: Double = 0.0,
    val alpha: Float = 0f,
    /** Lowest and highest note held steadily in this session (vocal range). */
    val lowest: Int? = null,
    val highest: Int? = null,
    /** Note the user wants to sing, highlighted on the graph. */
    val target: Int? = null,
)

/**
 * Recent pitch history for the graph, in a preallocated ring buffer. Written on the main thread
 * by [VoiceViewModel]; [version] changes on every write so the graph redraws (draw phase only).
 */
class PitchHistory(capacity: Int) {
    val times = LongArray(capacity)
    /** Pitch in MIDI units, NaN in silence. */
    val midis = FloatArray(capacity)
    var size = 0
        private set
    var next = 0
        private set
    val version = mutableLongStateOf(0L)

    fun add(timeNanos: Long, midi: Float) {
        times[next] = timeNanos
        midis[next] = midi
        next = (next + 1) % times.size
        if (size < times.size) size++
        version.longValue++
    }

    fun clear() {
        size = 0
        next = 0
        version.longValue++
    }

    /** Index of the i-th oldest entry. */
    fun indexOf(i: Int) = (next - size + i + times.size) % times.size

    /** Time of the newest reading in seconds (nanoTime base), or 0 if empty. */
    fun newestSeconds(): Double = if (size == 0) 0.0 else times[indexOf(size - 1)] / 1e9

    /** The history as a curve for [NoteLanesGraph] (times in seconds). */
    val curve = object : PitchCurve {
        override fun points(startSec: Double, endSec: Double, point: (Double, Float) -> Unit) {
            for (i in 0 until size) {
                val idx = indexOf(i)
                val t = times[idx] / 1e9
                if (t >= startSec && t <= endSec) point(t, midis[idx])
            }
        }
    }

    /** Median pitch of the last ~1.5 s of singing, or null if there was none. */
    fun recentMedian(): Float? {
        if (size == 0) return null
        val newest = times[indexOf(size - 1)]
        val values = ArrayList<Float>(160)
        for (i in size - 1 downTo 0) {
            val idx = indexOf(i)
            if (newest - times[idx] > 1_500_000_000L) break
            if (!midis[idx].isNaN()) values.add(midis[idx])
        }
        if (values.size < 10) return null
        values.sort()
        return values[values.size / 2]
    }
}

class VoiceViewModel(app: Application) : AndroidViewModel(app) {

    private val settings: StateFlow<AppSettings> =
        SettingsRepository.get(app).settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    // The recorder owns the microphone: the same sound feeds meters, recordings and this graph.
    private val recorder = RecorderEngine.get(app)
    private val noiseGate = NoiseGate()
    private val stabilizer = PitchStabilizer(medianSize = 5, confirmReadings = 3)
    private val tonePlayer = TonePlayer()
    private var listenJob: Job? = null

    /** About 10 s of readings (94 per second). */
    val history = PitchHistory(1024)

    private val _state = MutableStateFlow(VoiceUiState())
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()
    val tonePlaying: StateFlow<Boolean> = tonePlayer.isPlaying

    // A note counts for the vocal range only after it was held this long.
    private var heldNote: Int? = null
    private var heldSince = 0L

    fun startListening() {
        listenJob?.cancel()
        noiseGate.reset()
        stabilizer.reset()
        _state.update { it.copy(note = null) }
        recorder.startMonitoring()
        listenJob = viewModelScope.launch { recorder.pitch.collect(::onReading) }
    }

    fun stopListening() {
        listenJob?.cancel()
        recorder.stopMonitoring() // a running recording keeps the microphone open
        tonePlayer.stop()
        _state.update { it.copy(note = null, alpha = 0f) }
    }

    fun setTarget(note: Int?) = _state.update { it.copy(target = note?.coerceIn(LOWEST_TARGET, HIGHEST_TARGET)) }

    fun playTarget() {
        val target = _state.value.target ?: return
        if (tonePlayer.isPlaying.value) tonePlayer.stop()
        else tonePlayer.play(NoteMath.midiToFrequency(target.toDouble(), settings.value.a4), 1_500)
    }

    fun resetRange() {
        heldNote = null
        _state.update { it.copy(lowest = null, highest = null) }
    }

    private fun onReading(reading: PitchReading) {
        val s = settings.value
        // Every reading goes to the gate, which learns the room's noise from those without a note.
        val loudEnough = noiseGate.passes(reading, s.micMarginDb.toDouble())
        val midi = if (loudEnough && reading.hasClearPitch(MIN_CLARITY)) {
            NoteMath.frequencyToMidi(reading.frequency, s.a4)
        } else {
            Double.NaN
        }
        val pitch = stabilizer.push(midi, reading.timeNanos)
        history.add(reading.timeNanos, pitch.midi.toFloat())
        trackRange(if (pitch.isSounding) pitch.note else null, reading.timeNanos)
        _state.update {
            if (pitch.hasNote) {
                it.copy(note = pitch.note, cents = pitch.cents, alpha = pitch.alpha)
            } else {
                it.copy(note = null, alpha = 0f)
            }
        }
    }

    private fun trackRange(note: Int?, time: Long) {
        if (note == null || note != heldNote) {
            heldNote = note
            heldSince = time
            return
        }
        if (time - heldSince < HOLD_FOR_RANGE_NANOS) return
        _state.update {
            it.copy(
                lowest = minOf(it.lowest ?: note, note),
                highest = maxOf(it.highest ?: note, note),
            )
        }
    }

    override fun onCleared() {
        tonePlayer.release()
    }

    companion object {
        /** Voices are less pure than instruments: accept a lower clarity. */
        private const val MIN_CLARITY = 0.7
        private const val HOLD_FOR_RANGE_NANOS = 300_000_000L
        const val LOWEST_TARGET = 36 // Do2
        const val HIGHEST_TARGET = 84 // Do6
    }
}
