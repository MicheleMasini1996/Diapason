package it.michele.diapason

import it.michele.diapason.audio.piano.PianoSample
import it.michele.diapason.audio.piano.PianoSampleSet
import it.michele.diapason.audio.piano.PianoSynth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** The piano sound, with pure tones in place of the recordings. */
class PianoSynthTest {

    private val rate = 48_000
    private val sourceRate = 44_100

    /** One "recording" every three semitones, like the real set: a 3-second sine at the note's pitch. */
    private val samples = PianoSampleSet(
        (21..108 step 3).map { midi ->
            val f = 440.0 * 2.0.pow((midi - 69) / 12.0)
            val frames = 3 * sourceRate
            val data = ShortArray(frames * 2)
            for (i in 0 until frames) {
                val v = (8000 * sin(2 * PI * f * i / sourceRate)).roundToInt().toShort()
                data[2 * i] = v
                data[2 * i + 1] = v
            }
            PianoSample(midi, sourceRate, data)
        },
    )

    private fun synth() = PianoSynth(rate, samples)

    /** Renders [seconds] of sound, returning the left channel. */
    private fun PianoSynth.play(seconds: Double): FloatArray {
        val frames = (seconds * rate).toInt()
        val left = FloatArray(frames)
        var done = 0
        val block = FloatArray(256 * 2)
        while (done < frames) {
            val n = minOf(256, frames - done)
            render(block, n)
            for (i in 0 until n) left[done + i] = block[2 * i]
            done += n
        }
        return left
    }

    private fun peak(x: FloatArray) = x.maxOf { abs(it) }

    /** Frequency from the first and last upward zero crossing. */
    private fun frequency(x: FloatArray): Double {
        var first = -1.0
        var last = -1.0
        var count = 0
        for (i in 1 until x.size) {
            if (x[i - 1] < 0 && x[i] >= 0) {
                val t = i - 1 + x[i - 1] / (x[i - 1] - x[i]).toDouble()
                if (first < 0) first = t
                last = t
                count++
            }
        }
        return (count - 1) * rate / (last - first)
    }

    @Test
    fun keysWithTheirOwnRecordingSoundAtTheirPitch() {
        val s = synth()
        s.noteOn(69)
        assertEquals(440.0, frequency(s.play(0.5)), 0.05)
    }

    @Test
    fun keysInBetweenRetuneTheNearestRecording() {
        val s = synth()
        s.noteOn(70) // A♯4, from the A4 recording
        assertEquals(466.16, frequency(s.play(0.5)), 0.05)
        val t = synth()
        t.noteOn(68) // G♯4
        assertEquals(415.30, frequency(t.play(0.5)), 0.05)
    }

    @Test
    fun followsTheReferenceA() {
        val s = synth()
        s.a4 = 432.0
        s.noteOn(69)
        assertEquals(432.0, frequency(s.play(0.5)), 0.05)
        val u = synth().apply { a4 = 432.0 }
        u.noteOn(57) // A3
        assertEquals(216.0, frequency(u.play(0.5)), 0.05)
    }

    @Test
    fun releasingAKeyStopsTheNoteSoon() {
        val s = synth()
        s.noteOn(60)
        assertTrue(peak(s.play(0.3)) > 0.1)
        s.noteOff(60)
        s.play(PianoSynth.dampSeconds(60) + 0.05)
        assertTrue(s.isIdle)
    }

    @Test
    fun theSustainPedalKeepsReleasedNotesUntilItIsLifted() {
        val s = synth()
        s.setSustain(true)
        s.noteOn(60)
        s.play(0.1)
        s.noteOff(60)
        assertTrue(peak(s.play(1.0)) > 0.1)
        s.setSustain(false)
        s.play(PianoSynth.dampSeconds(60) + 0.05)
        assertTrue(s.isIdle)
    }

    @Test
    fun aKeyStillHeldKeepsSoundingWhenThePedalIsLifted() {
        val s = synth()
        s.setSustain(true)
        s.noteOn(60)
        s.play(0.1)
        s.setSustain(false)
        assertTrue(peak(s.play(1.0)) > 0.1)
    }

    @Test
    fun theTopKeysHaveNoDamper() {
        val s = synth()
        s.noteOn(96)
        s.play(0.1)
        s.noteOff(96)
        assertTrue(peak(s.play(0.5)) > 0.1)
    }

    @Test
    fun strikingAKeyAgainReplacesItsSoundSmoothly() {
        val s = synth()
        s.noteOn(69)
        val before = s.play(0.2)
        s.noteOn(69)
        val after = s.play(0.2)
        // A 440 Hz tone moves by at most 2π·440/48000 of its peak from one sample to the next:
        // anything much bigger would be a click.
        val all = before + after
        val maxStep = (1 until all.size).maxOf { abs(all[it] - all[it - 1]) }
        assertTrue(maxStep < 2 * PI * 440 / rate * peak(all) * 2.5)
        s.play(PianoSynth.RESTRIKE_FADE_SECONDS + 0.05)
        assertEquals(1, s.activeVoices)
    }

    @Test
    fun manyKeysAtOnceNeverClip() {
        val s = synth()
        s.setSustain(true)
        for (midi in 40..90) s.noteOn(midi)
        val out = s.play(1.0)
        assertTrue(peak(out) <= PianoSynth.LIMIT.toFloat() + 1e-4f)
        s.play(PianoSynth.STEAL_FADE_SECONDS + 0.05)
        assertTrue(s.activeVoices <= PianoSynth.SOFT_VOICE_LIMIT)
    }

    @Test
    fun allNotesOffSilencesEverything() {
        val s = synth()
        s.setSustain(true)
        for (midi in intArrayOf(48, 60, 64, 67, 96)) s.noteOn(midi)
        s.play(0.2)
        s.allNotesOff()
        s.play(PianoSynth.STEAL_FADE_SECONDS + 0.05)
        assertTrue(s.isIdle)
    }

    @Test
    fun notesEndWithTheirRecording() {
        val s = synth()
        s.noteOn(69)
        s.play(3.1)
        assertTrue(s.isIdle)
    }
}
