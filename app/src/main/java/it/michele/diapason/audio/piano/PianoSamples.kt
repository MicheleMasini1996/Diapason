package it.michele.diapason.audio.piano

import android.content.Context
import android.util.Log
import it.michele.diapason.audio.decodeAsset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The recorded piano: the Salamander Grand Piano by Alexander Holm (CC BY 3.0), one note every
 * three semitones from A0 to C8, kept in `assets/piano/<midi>.ogg`.
 *
 * The files are already shortened (10 s in the bass, 8 s above): a held piano note has faded
 * well down by then, and the whole piano fits in about 40 MB of memory.
 *
 * Decoding takes a few seconds, so the decoded notes are also kept in the cache folder: the next
 * times the piano loads in a fraction of a second. Android may clear that folder when the phone
 * is short of space; the notes are then decoded again.
 */
object PianoSamples {

    /** The keys of a full piano: A0 to C8. */
    const val LOWEST_KEY = 21
    const val HIGHEST_KEY = 108

    private const val SPACING = 3
    private val MIDIS = (LOWEST_KEY..HIGHEST_KEY step SPACING).toList()

    /** A sound below this (both channels together) is not yet the hammer. */
    private const val ONSET_LEVEL = 0.006f
    private const val PRE_ONSET_SECONDS = 0.003
    private const val FADE_SECONDS = 1.5

    /** Longest part of each recording kept. */
    fun keptSeconds(midi: Int): Double = if (midi < 45) 10.0 else 8.0

    /** Raise when the way the notes are prepared changes, so old caches are not used. */
    private const val CACHE_VERSION = 1

    /** Loads all the recordings. Throws IOException if one cannot be read. */
    suspend fun load(context: Context): PianoSampleSet = withContext(Dispatchers.Default) {
        val cacheDir = File(context.cacheDir, "piano-v$CACHE_VERSION")
        val workers = Semaphore(Runtime.getRuntime().availableProcessors().coerceIn(2, 6))
        coroutineScope {
            MIDIS.map { midi ->
                async {
                    workers.withPermit {
                        val cached = File(cacheDir, "$midi.pcm")
                        readCache(cached, midi) ?: decode(context, midi).also { writeCache(cached, it) }
                    }
                }
            }.awaitAll()
        }.let(::PianoSampleSet)
    }

    private suspend fun decode(context: Context, midi: Int): PianoSample {
        var data = ShortArray(1 shl 20)
        var size = 0
        var rate = 44_100
        decodeAsset(context, "piano/$midi.ogg") { block, frames, channels, sampleRate ->
            rate = sampleRate
            if (size + frames * 2 > data.size) data = data.copyOf(maxOf(data.size * 3 / 2, size + frames * 2))
            for (i in 0 until frames) {
                val l = block[i * channels]
                val r = if (channels > 1) block[i * channels + 1] else l
                data[size++] = toShort(l)
                data[size++] = toShort(r)
            }
        }
        val frames = size / 2
        // Start at the hammer: the silence before it would only delay the note.
        val threshold = (ONSET_LEVEL * 32768).toInt()
        val onset = (0 until frames).firstOrNull { abs(data[2 * it].toInt()) + abs(data[2 * it + 1].toInt()) > threshold } ?: 0
        val start = maxOf(0, onset - (PRE_ONSET_SECONDS * rate).toInt())
        val length = min(frames - start, (keptSeconds(midi) * rate).toInt())
        val kept = data.copyOfRange(2 * start, 2 * (start + length))
        // A soft fade at the end, so a note that is still sounding never stops with a click.
        val fade = min(length / 4, (FADE_SECONDS * rate).toInt())
        for (i in 0 until fade) {
            val gain = 0.5 + 0.5 * cos(PI * (i + 1) / fade)
            val f = length - fade + i
            kept[2 * f] = (kept[2 * f] * gain).roundToInt().toShort()
            kept[2 * f + 1] = (kept[2 * f + 1] * gain).roundToInt().toShort()
        }
        return PianoSample(midi, rate, kept)
    }

    /** A cached note: the sample rate, then the samples, little-endian. Null if missing or damaged. */
    private fun readCache(file: File, midi: Int): PianoSample? {
        if (file.length() < 8 || file.length() % 2 != 0L) return null
        return try {
            RandomAccessFile(file, "r").channel.use { channel ->
                val buffer = channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size()).order(ByteOrder.LITTLE_ENDIAN)
                val rate = buffer.getInt()
                val data = ShortArray(buffer.remaining() / 2)
                buffer.asShortBuffer().get(data)
                PianoSample(midi, rate, data)
            }
        } catch (e: IOException) {
            null
        }
    }

    /** Written to a temporary file first, so a half-written cache is never read. */
    private fun writeCache(file: File, sample: PianoSample) {
        try {
            file.parentFile?.mkdirs()
            val temp = File(file.path + ".tmp")
            val buffer = ByteBuffer.allocate(4 + sample.data.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            buffer.putInt(sample.sampleRate)
            buffer.asShortBuffer().put(sample.data)
            buffer.position(0)
            FileOutputStream(temp).channel.use { channel -> while (buffer.hasRemaining()) channel.write(buffer) }
            if (!temp.renameTo(file)) temp.delete()
        } catch (e: IOException) {
            Log.w("Piano", "Cannot cache note ${sample.midi}", e) // only slower next time
        }
    }

    private fun toShort(x: Float): Short = (x * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
}
