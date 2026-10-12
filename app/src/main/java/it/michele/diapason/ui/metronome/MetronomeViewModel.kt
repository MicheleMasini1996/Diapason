package it.michele.diapason.ui.metronome

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import it.michele.diapason.audio.metronome.ClickSound
import it.michele.diapason.audio.metronome.MAX_BPM
import it.michele.diapason.audio.metronome.MIN_BPM
import it.michele.diapason.audio.metronome.MetronomeEngine
import it.michele.diapason.audio.metronome.MetronomeSettings
import it.michele.diapason.audio.metronome.SpeedTrainer
import it.michele.diapason.audio.metronome.Subdivision
import it.michele.diapason.audio.metronome.VisualTick
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

/** Screen logic of the metronome. The sound runs in [MetronomeEngine], which outlives the screen. */
class MetronomeViewModel(app: Application) : AndroidViewModel(app) {

    private val engine = MetronomeEngine.get(app)

    val settings: StateFlow<MetronomeSettings> = engine.settings
    val isPlaying: StateFlow<Boolean> = engine.isPlaying
    val liveBpm: StateFlow<Int> = engine.liveBpm

    private val tapper = TapTempo()

    fun toggle() = engine.toggle()

    fun audibleTick(): VisualTick? = engine.audibleTick()

    fun setBpm(bpm: Int) = engine.update { it.copy(bpm = bpm.coerceIn(MIN_BPM, MAX_BPM)) }

    fun nudgeBpm(delta: Int) = setBpm(settings.value.bpm + delta)

    fun tap() {
        tapper.tap(SystemClock.elapsedRealtime())?.let(::setBpm)
    }

    fun setSignature(beats: Int, noteValue: Int) = engine.update { it.withSignature(beats, noteValue) }

    fun cycleAccent(beat: Int) = engine.update { it.withAccentCycled(beat) }

    fun setSubdivision(sub: Subdivision) = engine.update { it.copy(subdivision = sub) }

    fun setSound(sound: ClickSound) = engine.update { it.copy(sound = sound) }

    fun setVolume(volume: Float) = engine.update { it.copy(volume = volume) }

    fun setTrainer(transform: (SpeedTrainer) -> SpeedTrainer) =
        engine.update { it.copy(trainer = transform(it.trainer).normalized()) }
}

/**
 * Tap tempo: the average of the last few intervals between taps. A pause longer than
 * [resetMs] starts a new measurement, so an old tempo never mixes with a new one.
 */
class TapTempo(private val maxTaps: Int = 6, private val resetMs: Long = 2_000) {
    private val taps = ArrayDeque<Long>()

    /** Registers a tap at [timeMs]; returns the tempo once there are at least two taps. */
    fun tap(timeMs: Long): Int? {
        if (taps.isNotEmpty() && timeMs - taps.last() > resetMs) taps.clear()
        taps.addLast(timeMs)
        while (taps.size > maxTaps) taps.removeFirst()
        if (taps.size < 2) return null
        val average = (taps.last() - taps.first()).toDouble() / (taps.size - 1)
        return (60_000 / average).roundToInt().coerceIn(MIN_BPM, MAX_BPM)
    }
}
