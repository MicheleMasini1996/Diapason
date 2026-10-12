package it.michele.diapason.audio.metronome

import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/** What a tick sounds like. The first three have a sound; [ClickSounds] relies on this order. */
enum class TickKind { ACCENT, NORMAL, SUBDIVISION, MUTED }

/** Receives ticks from [MetronomeScheduler.render]. Runs on the audio thread: no allocations, no blocking. */
fun interface TickSink {
    /** [offset] is the frame inside the block; [beat] (in the bar), [sub] (in the beat) and [bar] count from 0. */
    fun onTick(offset: Int, kind: TickKind, beat: Int, sub: Int, bar: Int)
}

/** What the scheduler plays. Built from [MetronomeSettings.toConfig]. */
data class MetronomeConfig(
    val bpm: Double,
    val beatsPerBar: Int = 4,
    val subdivision: Subdivision = Subdivision.NONE,
    val accents: List<BeatAccent> = defaultAccents(beatsPerBar, 4),
    val trainer: SpeedTrainer = SpeedTrainer(),
) {
    init {
        require(bpm > 0.0) { "bpm must be positive" }
        require(beatsPerBar >= 1) { "a bar needs at least one beat" }
    }
}

/**
 * Decides on which audio frame every click falls. Pure logic, no Android, so it is unit-tested.
 *
 * The audio thread calls [render] for consecutive blocks; the scheduler reports the ticks inside
 * each block with their exact frame offset, so the clicks are mixed sample-accurately.
 *
 * Beat n after the "anchor" starts at `anchorFrame + n * beatFrames`, in double precision. The
 * position is computed, never accumulated, so rounding errors cannot add up: the click grid does
 * not drift even after hours. A tempo change only moves the anchor.
 *
 * Not thread-safe, except [setConfig]: it may be called from any thread and takes effect at the
 * start of the next [render].
 */
class MetronomeScheduler(
    private val sampleRate: Int,
    config: MetronomeConfig,
    firstTickFrame: Long = 0,
) {
    private val pending = AtomicReference<MetronomeConfig?>(null)
    private var config = config

    /** The tempo being played. It differs from the config while the speed trainer raises it. */
    var bpm = config.bpm
        private set

    private var anchorFrame = firstTickFrame.toDouble()
    private var beatsSinceAnchor = 0L
    private var beatFrames = framesPerBeat(bpm)

    // Musical position of the next tick.
    private var beat = 0
    private var sub = 0
    private var bar = 0

    private var barsAtTempo = 0
    private var started = false
    private var lastTickFrame = 0.0

    fun setConfig(config: MetronomeConfig) = pending.set(config)

    /** Reports every tick that falls in the frames `[startFrame, startFrame + frames)`. */
    fun render(startFrame: Long, frames: Int, sink: TickSink) {
        pending.getAndSet(null)?.let { apply(it, startFrame) }
        val end = startFrame + frames
        while (true) {
            val position = nextTickPosition()
            val frame = position.roundToLong()
            if (frame >= end) return
            sink.onTick((frame - startFrame).toInt(), kindOf(beat, sub), beat, sub, bar)
            started = true
            lastTickFrame = position
            if (++sub >= config.subdivision.perBeat) {
                sub = 0
                nextBeat()
            }
        }
    }

    private fun framesPerBeat(bpm: Double) = sampleRate * 60.0 / bpm

    private fun beatStart() = anchorFrame + beatsSinceAnchor * beatFrames

    private fun nextTickPosition() = beatStart() + sub * beatFrames / config.subdivision.perBeat

    private fun kindOf(beat: Int, sub: Int): TickKind {
        val accent = config.accents.getOrElse(beat) { BeatAccent.NORMAL }
        return when {
            // A muted beat is a rest: its subdivisions are silent too.
            accent == BeatAccent.MUTED -> TickKind.MUTED
            sub > 0 -> TickKind.SUBDIVISION
            accent == BeatAccent.ACCENT -> TickKind.ACCENT
            else -> TickKind.NORMAL
        }
    }

    private fun nextBeat() {
        beatsSinceAnchor++
        if (++beat < config.beatsPerBar) return
        beat = 0
        bar++
        val trainer = config.trainer
        if (!trainer.enabled || bpm >= trainer.targetBpm || ++barsAtTempo < trainer.everyBars) return
        barsAtTempo = 0
        // The downbeat stays where the old tempo puts it; the new bar is played at the new tempo.
        anchorAt(beatStart(), min(bpm + trainer.stepBpm, trainer.targetBpm.toDouble()))
    }

    /** Restarts the beat grid: the current beat starts at [frame] and lasts one beat at [newBpm]. */
    private fun anchorAt(frame: Double, newBpm: Double) {
        anchorFrame = frame
        beatsSinceAnchor = 0
        bpm = newBpm
        beatFrames = framesPerBeat(newBpm)
    }

    private fun apply(new: MetronomeConfig, now: Long) {
        val old = config
        config = new
        if (new.trainer != old.trainer) barsAtTempo = 0

        // Shorter bar: past its end, the next beat starts a new bar.
        if (beat >= new.beatsPerBar) {
            if (sub == 0) {
                beat = 0
                bar++
            } else {
                beat = new.beatsPerBar - 1
            }
        }

        // A tempo set by the user, or switching the trainer off, replaces the trainer's tempo.
        val newBpm = if (new.bpm != old.bpm || !new.trainer.enabled) new.bpm else bpm
        if (newBpm != bpm) {
            retime(newBpm, now, old.subdivision.perBeat)
            barsAtTempo = 0
        }

        if (new.subdivision != old.subdivision) resubdivide(now)
    }

    /**
     * Changes tempo from the next tick on: it comes one step (at the new tempo) after the last
     * tick, or right now if that moment has already passed. No click is doubled or skipped.
     */
    private fun retime(newBpm: Double, now: Long, perBeat: Int) {
        val newBeatFrames = framesPerBeat(newBpm)
        val next = if (started) max(lastTickFrame + newBeatFrames / perBeat, now.toDouble()) else beatStart()
        anchorAt(next - sub * newBeatFrames / perBeat, newBpm)
    }

    /** New subdivision: the beat grid stays, the next tick is the first new sub-position not yet due. */
    private fun resubdivide(now: Long) {
        val perBeat = config.subdivision.perBeat
        val start = beatStart()
        var k = 0
        while (k < perBeat && (start + k * beatFrames / perBeat).roundToLong() < now) k++
        if (k < perBeat) {
            sub = k
        } else {
            sub = 0
            nextBeat()
        }
    }
}
