package it.michele.diapason.ui.piano

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import it.michele.diapason.audio.piano.PianoPlayer
import it.michele.diapason.audio.piano.PianoSampleSet
import it.michele.diapason.audio.piano.PianoSamples
import it.michele.diapason.data.SettingsRepository
import it.michele.diapason.ui.tuner.ReferencePitch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Screen logic of the piano. The recorded notes (about 40 MB) are loaded when the screen opens
 * and freed a minute after it is left, so a quick look at another tab does not reload them.
 */
class PianoViewModel(app: Application) : AndroidViewModel(app) {

    enum class Status { LOADING, READY, FAILED }

    private val player = PianoPlayer(app)
    private val settingsRepository = SettingsRepository.get(app)
    private var samples: PianoSampleSet? = null
    private var loading: Job? = null
    private var freeing: Job? = null
    private var visible = false
    private var a4 = 440.0
    private val downCount = IntArray(128)

    private val _status = MutableStateFlow(Status.LOADING)
    val status: StateFlow<Status> = _status.asStateFlow()

    private val _sustain = MutableStateFlow(false)
    val sustain: StateFlow<Boolean> = _sustain.asStateFlow()

    /** Keys held down now, from low to high. */
    private val _held = MutableStateFlow<List<Int>>(emptyList())
    val held: StateFlow<List<Int>> = _held.asStateFlow()

    /** The last keys held together, shown after they are released. */
    private val _last = MutableStateFlow<List<Int>>(emptyList())
    val last: StateFlow<List<Int>> = _last.asStateFlow()

    private val _zoom = MutableStateFlow(DEFAULT_ZOOM)
    val zoom: StateFlow<Int> = _zoom.asStateFlow()

    /** Centre of the visible part of the keyboard, in white keys from the left end. */
    private val _center = MutableStateFlow(KeyboardLayout.middleC + 4)
    val center: StateFlow<Float> = _center.asStateFlow()

    init {
        viewModelScope.launch {
            settingsRepository.settings.map { it.a4 }.distinctUntilChanged().collect {
                a4 = it
                player.setReference(it)
            }
        }
    }

    /** The screen is visible: get the sound ready. */
    fun onShown() {
        visible = true
        freeing?.cancel()
        startPlayer()
        if (samples == null && loading?.isActive != true) {
            _status.value = Status.LOADING
            loading = viewModelScope.launch {
                try {
                    samples = PianoSamples.load(getApplication())
                    _status.value = Status.READY
                    startPlayer()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.e("Piano", "Cannot load the piano sounds", e)
                    _status.value = Status.FAILED
                }
            }
        }
    }

    /** The screen is hidden: let go of every key and close the sound output. */
    fun onHidden() {
        visible = false
        downCount.fill(0)
        _held.value = emptyList()
        player.stop()
        freeing?.cancel()
        freeing = viewModelScope.launch {
            delay(FREE_AFTER_MS)
            loading?.cancel()
            samples = null
        }
    }

    fun press(midi: Int) {
        if (!player.isRunning) startPlayer()
        downCount[midi]++
        player.noteOn(midi)
        updateHeld()
    }

    fun release(midi: Int) {
        if (downCount[midi] == 0) return
        if (--downCount[midi] == 0) player.noteOff(midi)
        updateHeld()
    }

    fun toggleSustain() {
        _sustain.value = !_sustain.value
        player.setSustain(_sustain.value)
    }

    fun zoomBy(delta: Int) {
        _zoom.value = (_zoom.value + delta).coerceIn(0, KEY_WIDTHS_DP.lastIndex)
    }

    /** Shows the part of the keyboard centred on [center], [visible] white keys wide. */
    fun moveTo(center: Float, visible: Float) {
        _center.value = KeyboardLayout.clampCenter(center, visible)
    }

    fun shiftOctave(direction: Int, visible: Float) = moveTo(KeyboardLayout.clampCenter(_center.value, visible) + 7 * direction, visible)

    fun setReferencePitch(hz: Double) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(a4 = hz.coerceIn(ReferencePitch.MIN, ReferencePitch.MAX)) }
        }
    }

    private fun startPlayer() {
        val set = samples ?: return
        if (!visible || player.isRunning) return
        player.start(set, a4)
        player.setSustain(_sustain.value)
    }

    private fun updateHeld() {
        val keys = downCount.indices.filter { downCount[it] > 0 }
        _held.value = keys
        if (keys.isNotEmpty()) _last.value = keys
    }

    override fun onCleared() {
        player.stop()
    }

    companion object {
        /** Widths of a white key, from small to big. */
        val KEY_WIDTHS_DP = floatArrayOf(32f, 40f, 48f, 60f, 76f, 96f)
        const val DEFAULT_ZOOM = 2
        private const val FREE_AFTER_MS = 60_000L
    }
}
