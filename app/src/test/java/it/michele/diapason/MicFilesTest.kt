package it.michele.diapason

import it.michele.diapason.audio.mic.MicPitchSource
import it.michele.diapason.audio.mic.NoiseGate
import it.michele.diapason.audio.mic.PitchReading
import it.michele.diapason.audio.mic.PitchStabilizer
import it.michele.diapason.audio.pitch.NoteFormat
import it.michele.diapason.audio.pitch.NoteMath
import it.michele.diapason.audio.pitch.PitchDetector
import it.michele.diapason.data.AppSettings
import it.michele.diapason.ui.tuner.TUNER_MIN_CLARITY
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Plays real microphone recordings through the tuner on the PC, to check what the needle would
 * show: prints, for each file, the room noise and every note shown with its time and cents
 * (asserts nothing). Needs `-PmicTestDir=<dir>` with mono float32 files named
 * "<name>@<rate>.f32", raw from the phone's microphone; skipped otherwise.
 */
class MicFilesTest {

    private val dir = System.getenv("DIAPASON_MIC_TEST_DIR")?.takeIf { it.isNotBlank() }?.let(::File)

    private fun read(file: File): FloatArray {
        val buffer = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(buffer.remaining()).also { buffer.get(it) }
    }

    /** A note shown without a break, from [start] to [end] seconds. */
    private class Shown(val note: Int, val start: Double, var end: Double, var centsSum: Double = 0.0, var n: Int = 0)

    /** The tuner's chain, as in TunerViewModel: detector, noise gate, clarity, stabilizer. */
    private fun tune(samples: FloatArray, rate: Int): Pair<List<Shown>, Double> {
        val config = MicPitchSource.Config.TUNER
        val settings = AppSettings()
        val detector = PitchDetector(rate, config.windowSize, config.minFrequency, config.maxFrequency)
        val gate = NoiseGate()
        val stabilizer = PitchStabilizer(medianSize = 5)
        val shown = ArrayList<Shown>()
        var start = 0
        while (start + config.windowSize <= samples.size) {
            val seconds = (start + config.windowSize).toDouble() / rate
            val r = detector.detect(samples.copyOfRange(start, start + config.windowSize))
            val reading = PitchReading(r.frequency, r.clarity, r.levelDb, (seconds * 1e9).toLong())
            val loudEnough = gate.passes(reading, settings.micMarginDb.toDouble())
            val midi = if (loudEnough && reading.hasClearPitch(TUNER_MIN_CLARITY)) NoteMath.frequencyToMidi(r.frequency, settings.a4) else Double.NaN
            val pitch = stabilizer.push(midi, reading.timeNanos)
            if (pitch.hasNote && pitch.isSounding) {
                val last = shown.lastOrNull()?.takeIf { it.note == pitch.note && seconds - it.end < 0.1 }
                    ?: Shown(pitch.note, seconds, seconds).also { shown.add(it) }
                last.end = seconds
                last.centsSum += pitch.cents
                last.n++
            }
            start += config.hopSize
        }
        return shown to gate.noiseDb
    }

    @Test
    fun tuneRecordings() {
        assumeTrue("set -PmicTestDir to run", dir?.isDirectory == true)
        for (file in dir!!.listFiles { f -> f.name.endsWith(".f32") }!!.sortedBy { it.name }) {
            val rate = file.name.substringAfterLast('@').removeSuffix(".f32").toInt()
            val (shown, noise) = tune(read(file), rate)
            println("== %s  room noise %.1f dBFS  needle on %.1f s".format(file.name, noise, shown.sumOf { it.end - it.start }))
            for (s in shown.filter { it.end - it.start >= 0.1 }) {
                val name = NoteMath.label(s.note, NoteFormat()).toString()
                println("   %5.2f-%5.2f s  %-4s %+4.0f ¢".format(s.start, s.end, name, s.centsSum / s.n))
            }
        }
    }
}
