package it.michele.diapason

import it.michele.diapason.audio.analysis.KeyAnalyzer
import it.michele.diapason.audio.analysis.KeyTrack
import it.michele.diapason.audio.analysis.SungNote
import it.michele.diapason.audio.analysis.TuningReference
import it.michele.diapason.audio.analysis.scoreSinging
import it.michele.diapason.audio.analysis.singingSpan
import it.michele.diapason.audio.analysis.sungNotes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

class SingingAnalysisTest {

    private val hop = 0.0116

    private fun hz(midi: Double) = (440.0 * 2.0.pow((midi - 69) / 12)).toFloat()

    /** A pitch track of held notes (with vibrato) separated by short silences. */
    private fun track(vararg notes: Pair<Double, Double>): FloatArray {
        val out = ArrayList<Float>()
        for ((midi, seconds) in notes) {
            val frames = (seconds / hop).toInt()
            for (i in 0 until frames) out += hz(midi + 0.3 * sin(2 * PI * 5.5 * i * hop)) // ±30 cents vibrato
            repeat(8) { out += Float.NaN }
        }
        return out.toFloatArray()
    }

    @Test
    fun heldNotesAreFoundDespiteVibrato() {
        val notes = sungNotes(track(60.0 to 0.8, 64.0 to 0.5, 67.0 to 1.2), hop)
        assertEquals(3, notes.size)
        assertEquals(60.0, notes[0].midi, 0.15)
        assertEquals(64.0, notes[1].midi, 0.15)
        assertEquals(67.0, notes[2].midi, 0.15)
    }

    @Test
    fun aJumpStartsANewNote() {
        val legato = FloatArray(200) { if (it < 100) hz(60.0) else hz(62.0) }
        val notes = sungNotes(legato, hop)
        assertEquals(2, notes.size)
    }

    @Test
    fun talkingBeforeSingingIsFoundAndCanBeCut() {
        val random = Random(3)
        val out = ArrayList<Float>()
        // 12 s of talk: short syllables with a gliding pitch.
        while (out.size * hop < 12) {
            val n = 8 + random.nextInt(12)
            val start = 52 + random.nextDouble() * 6
            for (i in 0 until n) out += hz(start - 0.25 * i)
            repeat(5 + random.nextInt(20)) { out += Float.NaN }
        }
        val talkEnd = out.size * hop
        // Then 30 s of singing.
        val song = track(*Array(30) { (55.0 + (it % 5) * 2) to 0.9 })
        out.addAll(song.toList())
        val span = singingSpan(sungNotes(out.toFloatArray(), hop), out.size * hop)
        assertNotNull(span)
        assertEquals(talkEnd, span!!.first, 1.5)
    }

    @Test
    fun onlySingingNeedsNoCut() {
        val song = track(*Array(30) { (55.0 + (it % 5) * 2) to 0.9 })
        assertNull(singingSpan(sungNotes(song, hop), song.size * hop))
    }

    /** Chords on a synthetic band at 22.05 kHz, [cents] off from A = 440 Hz. */
    private fun band(chords: List<IntArray>, secondsEach: Double, cents: Double = 0.0): KeyTrack {
        val rate = 22_050
        val analyzer = KeyAnalyzer(rate)
        val block = FloatArray(4096)
        var t = 0L
        for (chord in chords) {
            val frames = (secondsEach * rate).toLong()
            var done = 0L
            while (done < frames) {
                val n = minOf(block.size.toLong(), frames - done).toInt()
                for (i in 0 until n) {
                    var v = 0.0
                    for (note in chord) {
                        val f = 440.0 * 2.0.pow((note - 69 + cents / 100) / 12)
                        for (h in 1..4) v += 0.2 / h * sin(2 * PI * f * h * (t + i) / rate)
                    }
                    block[i] = (v / chord.size).toFloat()
                }
                analyzer.add(block, n, 1)
                done += n
                t += n
            }
        }
        return analyzer.finish()
    }

    private val cMajor = listOf(intArrayOf(48, 60, 64, 67), intArrayOf(53, 65, 69, 72), intArrayOf(55, 67, 71, 74), intArrayOf(48, 60, 64, 67))
    private val dMajor = listOf(intArrayOf(50, 62, 66, 69), intArrayOf(55, 67, 71, 74), intArrayOf(57, 69, 73, 76), intArrayOf(50, 62, 66, 69))

    @Test
    fun keyAndModulationAreFollowed() {
        val key = band(List(4) { cMajor }.flatten() + List(4) { dMajor }.flatten(), 2.0)
        assertEquals(0, key.keys[key.windowAt(8.0)]) // C major
        assertEquals(2, key.keys[key.windowAt(56.0)]) // D major
        assertTrue(key.allowedAt(8.0)!![4]) // E fits in C major
        assertTrue(!key.allowedAt(8.0)!![6]) // F sharp does not
        assertTrue(key.allowedAt(56.0)!![6]) // but it does in D major
    }

    @Test
    fun theBandsTuningIsFound() {
        for (cents in listOf(0.0, 20.0, -20.0, -40.0)) {
            val key = band(List(4) { cMajor }.flatten(), 2.0, cents = cents)
            assertEquals("band at $cents cents", cents, key.tuning.cents, 2.0)
            assertTrue("band at $cents cents is clear", key.tuning.clear)
        }
    }

    @Test
    fun scoresRewardSingingInTuneOnTheKey() {
        val key = band(List(6) { cMajor }.flatten(), 2.0)
        val scale = listOf(60, 62, 64, 65, 67, 69, 71)
        fun melody(offsetCents: Double, wrongEvery: Int = 0) = (0 until 40).map { i ->
            val note = if (wrongEvery > 0 && i % wrongEvery == 0) 61 else scale[i % scale.size]
            SungNote(i * 1.0, i * 1.0 + 0.8, note + offsetCents / 100)
        }
        val reference = TuningReference.ofBase(key, 440.0)
        val good = scoreSinging(melody(0.0), key, reference)!!
        val flat = scoreSinging(melody(-30.0), key, reference)!!
        val wrong = scoreSinging(melody(0.0, wrongEvery = 4), key, reference)!!
        assertTrue("good ${good.score}", good.score >= 95)
        assertTrue("30 cents flat ${flat.score}", flat.score in 50..65)
        assertTrue("wrong notes ${wrong.score}", wrong.score in 65..80)
        assertEquals(100, good.inScalePercent)
        assertEquals(30, flat.centsOff)
    }

    @Test
    fun aBadPassageIsPointedOut() {
        val key = band(List(6) { cMajor }.flatten(), 2.0)
        val notes = (0 until 40).map { i ->
            val off = if (i in 20..23) 0.45 else 0.0 // 45 cents sharp around 20-24 s
            SungNote(i * 1.0, i * 1.0 + 0.8, 60.0 + off)
        }
        val score = scoreSinging(notes, key, TuningReference.ofBase(key, 440.0))!!
        assertTrue(score.weakSpots.isNotEmpty())
        assertEquals(20_000.0, score.weakSpots.first().startMs.toDouble(), 1_500.0)
    }
}
