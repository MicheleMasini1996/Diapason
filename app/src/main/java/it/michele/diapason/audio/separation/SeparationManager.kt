package it.michele.diapason.audio.separation

import android.content.Context
import android.os.SystemClock
import android.util.Log
import it.michele.diapason.R
import it.michele.diapason.audio.recorder.FlacEncoder
import it.michele.diapason.library.LibraryRepository
import it.michele.diapason.library.Song
import it.michele.diapason.separation.MdxConfig
import it.michele.diapason.separation.VocalSeparator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.io.File
import kotlin.coroutines.coroutineContext

/** What the separation is doing right now. */
sealed interface SeparationStep {
    data class DownloadingModel(val progress: Float) : SeparationStep
    data class Decoding(val progress: Float) : SeparationStep
    data class Separating(val progress: Float, val remainingSeconds: Int?) : SeparationStep
}

data class SeparationState(
    /** Song being separated (only one at a time: it uses the whole processor). */
    val songId: String? = null,
    val step: SeparationStep? = null,
    /** Last failure: song id and a message for the user. */
    val error: Pair<String, String>? = null,
)

/**
 * Splits songs into voice and base ("Kim_Vocal_2" model). Steps: get the model, decode the song
 * to a temporary file, run the model chunk by chunk, save both stems in one 4-channel FLAC
 * file (base left/right, voice left/right) so they always stay in sync.
 * Runs in the background; [SeparationService] keeps the app alive meanwhile.
 */
class SeparationManager private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val library = LibraryRepository.get(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val models = ModelStore(appContext)

    private val _state = MutableStateFlow(SeparationState())
    val state: StateFlow<SeparationState> = _state.asStateFlow()

    private var job: Job? = null

    /** Why the separation was stopped, when Android stopped it rather than the user. */
    @Volatile private var cancelReason: String? = null

    fun start(song: Song) {
        if (job?.isActive == true) return
        cancelReason = null
        _state.value = SeparationState(songId = song.id, step = SeparationStep.Decoding(0f))
        SeparationService.start(appContext)
        job = scope.launch { run(song) }
    }

    /** Stops the separation. [reason], if given, is shown on the song screen afterwards. */
    fun cancel(reason: String? = null) {
        cancelReason = reason
        job?.cancel()
    }

    private suspend fun run(song: Song) {
        val config = MdxConfig.KIM_VOCAL_2
        val temp = File(appContext.cacheDir, "separation-${song.id}.f32")
        val output = File(library.audioDir, "${song.id}.stems.flac")
        val partial = File(output.path + ".part")
        try {
            if (!models.isReady) {
                set(song.id, SeparationStep.DownloadingModel(0f))
                models.ensure { set(song.id, SeparationStep.DownloadingModel(it)) }
            }
            set(song.id, SeparationStep.Decoding(0f))
            val frames = SongDecoder.decodeToFile(library.songFile(song), temp, config.sampleRate) {
                set(song.id, SeparationStep.Decoding(it))
            }
            set(song.id, SeparationStep.Separating(0f, null))
            val job = coroutineContext.job
            val started = SystemClock.elapsedRealtime()
            val threads = CpuCores.separationThreads()
            val finished = OrtSpectrogramModel(models.modelFile, config, threads).use { model ->
                FileStereoSource(temp, frames).use { source ->
                    val encoder = FlacEncoder(partial, config.sampleRate, channels = 4, bitsPerSample = 16)
                    val interleaved = FloatArray(config.generated * 4)
                    val ok = VocalSeparator(config, model).separate(
                        source = source,
                        sink = { vl, vr, bl, br, n ->
                            for (i in 0 until n) {
                                interleaved[i * 4] = bl[i]
                                interleaved[i * 4 + 1] = br[i]
                                interleaved[i * 4 + 2] = vl[i]
                                interleaved[i * 4 + 3] = vr[i]
                            }
                            encoder.write(interleaved, n)
                        },
                        onProgress = { p ->
                            val elapsed = (SystemClock.elapsedRealtime() - started) / 1000f
                            val remaining = if (p > 0.02f) (elapsed / p * (1 - p)).toInt() else null
                            set(song.id, SeparationStep.Separating(p, remaining))
                        },
                        isCancelled = { !job.isActive },
                    )
                    if (ok) encoder.close() else encoder.discard()
                    ok
                }
            }
            if (finished && partial.renameTo(output)) {
                library.updateSong(song.id) { it.copy(stemsFileName = output.name) }
                Log.i(TAG, "Separated ${song.title} in ${(SystemClock.elapsedRealtime() - started) / 1000} s ($threads threads)")
            }
            // Not finished: cancelled while separating (the separator stops without an exception).
            _state.value = if (finished) SeparationState() else stopped(song.id)
        } catch (e: CancellationException) {
            _state.value = stopped(song.id)
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "Separation failed", e)
            val message = (e as? UserFacingException)?.let { appContext.getString(it.messageRes, *it.args) }
                ?: appContext.getString(R.string.sep_error_generic)
            _state.value = SeparationState(error = song.id to message)
        } finally {
            temp.delete()
            partial.delete()
        }
    }

    private fun set(songId: String, step: SeparationStep) {
        _state.value = SeparationState(songId = songId, step = step)
    }

    /** State after a cancel: nothing to say if the user asked for it, else the reason. */
    private fun stopped(songId: String) = SeparationState(error = cancelReason?.let { songId to it })

    companion object {
        private const val TAG = "Separation"

        @Volatile private var instance: SeparationManager? = null

        fun get(context: Context): SeparationManager =
            instance ?: synchronized(this) {
                instance ?: SeparationManager(context).also { instance = it }
            }
    }
}
