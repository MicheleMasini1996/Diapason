package it.michele.diapason

import it.michele.diapason.audio.metronome.BeatAccent
import it.michele.diapason.audio.metronome.MetronomeConfig
import it.michele.diapason.audio.metronome.MetronomeScheduler
import it.michele.diapason.audio.metronome.SpeedTrainer
import it.michele.diapason.audio.metronome.Subdivision
import it.michele.diapason.audio.metronome.TickKind
import it.michele.diapason.audio.metronome.defaultAccents
import it.michele.diapason.ui.metronome.TapTempo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToLong

class MetronomeSchedulerTest {

    private val rate = 48_000
    private val block = 256

    private data class Tick(val frame: Long, val kind: TickKind, val beat: Int, val sub: Int, val bar: Int)

    /** Renders [blocks] blocks; [beforeBlock] may change the config between blocks. */
    private fun run(
        scheduler: MetronomeScheduler,
        blocks: Int,
        beforeBlock: (Int) -> Unit = {},
    ): List<Tick> {
        val ticks = ArrayList<Tick>()
        var frame = 0L
        repeat(blocks) { b ->
            beforeBlock(b)
            val start = frame
            scheduler.render(start, block) { offset, kind, beat, sub, bar ->
                ticks.add(Tick(start + offset, kind, beat, sub, bar))
            }
            frame += block
        }
        return ticks
    }

    private fun blocksFor(seconds: Double) = (seconds * rate / block).toInt()

    @Test
    fun noDriftAfterTenMinutes() {
        val bpm = 137.0
        val ticks = run(MetronomeScheduler(rate, MetronomeConfig(bpm)), blocksFor(600.0))
        val beatFrames = rate * 60.0 / bpm
        assertTrue(ticks.size > 1300)
        ticks.forEachIndexed { n, t ->
            assertTrue("tick $n off by ${t.frame - n * beatFrames}", abs(t.frame - n * beatFrames) <= 1.0)
        }
    }

    @Test
    fun accentsFollowThePattern() {
        val accents = listOf(BeatAccent.ACCENT, BeatAccent.NORMAL, BeatAccent.MUTED, BeatAccent.NORMAL)
        val ticks = run(MetronomeScheduler(rate, MetronomeConfig(120.0, 4, accents = accents)), blocksFor(4.1))
        assertEquals(listOf(TickKind.ACCENT, TickKind.NORMAL, TickKind.MUTED, TickKind.NORMAL), ticks.take(4).map { it.kind })
        assertEquals(TickKind.ACCENT, ticks[4].kind)
        assertEquals(1, ticks[4].bar)
    }

    @Test
    fun tripletsSplitTheBeatInThree() {
        val config = MetronomeConfig(60.0, 2, Subdivision.TRIPLETS, defaultAccents(2, 4))
        val ticks = run(MetronomeScheduler(rate, config), blocksFor(2.05))
        assertEquals(listOf(0L, 16_000L, 32_000L, 48_000L, 64_000L, 80_000L), ticks.take(6).map { it.frame })
        assertEquals(listOf(0, 1, 2, 0, 1, 2), ticks.take(6).map { it.sub })
        assertEquals(TickKind.SUBDIVISION, ticks[1].kind)
    }

    @Test
    fun compoundMetersAccentEveryThirdEighth() {
        assertEquals(
            listOf(BeatAccent.ACCENT, BeatAccent.NORMAL, BeatAccent.NORMAL, BeatAccent.ACCENT, BeatAccent.NORMAL, BeatAccent.NORMAL),
            defaultAccents(6, 8),
        )
        assertEquals(BeatAccent.ACCENT, defaultAccents(7, 8)[0])
        assertEquals(1, defaultAccents(7, 8).count { it == BeatAccent.ACCENT })
    }

    @Test
    fun tempoChangeNeitherDoublesNorSkipsATick() {
        val scheduler = MetronomeScheduler(rate, MetronomeConfig(60.0))
        // Change from 60 to 120 BPM halfway between the 2nd and 3rd beat.
        val changeBlock = (1.5 * rate / block).toInt()
        val ticks = run(scheduler, blocksFor(4.0)) { b -> if (b == changeBlock) scheduler.setConfig(MetronomeConfig(120.0)) }
        val gaps = ticks.zipWithNext { a, b -> b.frame - a.frame }
        // Old gaps are one second, new gaps half a second: never anything shorter or longer.
        assertTrue(gaps.all { it == 48_000L || it == 24_000L })
        assertEquals(48_000L, gaps[0])
        assertEquals(24_000L, gaps.last())
    }

    @Test
    fun trainerRaisesTempoAtBarBoundaries() {
        val trainer = SpeedTrainer(enabled = true, stepBpm = 10, everyBars = 1, targetBpm = 80)
        val scheduler = MetronomeScheduler(rate, MetronomeConfig(60.0, 2, trainer = trainer))
        val ticks = run(scheduler, blocksFor(6.0))
        val gaps = ticks.zipWithNext { a, b -> b.frame - a.frame }
        // Bar 1 at 60 BPM, bar 2 at 70 BPM, then capped at 80 BPM.
        assertEquals(48_000L, gaps[0])
        assertTrue(abs(gaps[2] - (rate * 60.0 / 70).roundToLong()) <= 1)
        assertTrue(abs(gaps.last() - (rate * 60.0 / 80).roundToLong()) <= 1)
        assertEquals(80.0, scheduler.bpm, 0.0)
    }

    @Test
    fun tapTempoAveragesAndResets() {
        val tapper = TapTempo()
        assertNull(tapper.tap(0))
        assertEquals(120, tapper.tap(500))
        assertEquals(120, tapper.tap(1_000))
        // A long pause starts over.
        assertNull(tapper.tap(10_000))
        assertEquals(100, tapper.tap(10_600))
    }
}
