package it.michele.diapason.audio.recorder

import android.content.Context
import it.michele.diapason.data.SettingsRepository
import it.michele.diapason.library.LibraryRepository
import it.michele.diapason.library.Recording
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File

/** Free recordings of the "Registra" screen: starts them and files them in the library. */
class StudioRecorder private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val engine = RecorderEngine.get(appContext)
    private val library = LibraryRepository.get(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _justSaved = MutableStateFlow<String?>(null)

    /** Id of the recording just saved, waiting for its title (asked once, right after REC). */
    val justSaved: StateFlow<String?> = _justSaved.asStateFlow()

    fun titleAsked() {
        _justSaved.value = null
    }

    /** Starts a new recording in the format chosen in the settings. */
    suspend fun start(): Boolean {
        val format = SettingsRepository.get(appContext).settings.first().recordingFormat
        val id = LibraryRepository.newId()
        val file = File(library.recordingsDir, "$id.${format.extension}")
        val createdAt = System.currentTimeMillis()
        return engine.startRecording(file, format) { result ->
            // A tap by mistake should not leave an empty recording behind.
            if (result.durationMs < MIN_DURATION_MS) {
                result.file.delete()
                return@startRecording
            }
            scope.launch {
                library.addRecording(
                    Recording(
                        id = id,
                        date = createdAt,
                        fileName = file.name,
                        createdAt = createdAt,
                        durationMs = result.durationMs,
                        sampleRate = result.sampleRate,
                        channels = result.channels,
                        sizeBytes = result.file.length(),
                    ),
                )
                _justSaved.value = id
            }
        }
    }

    companion object {
        private const val MIN_DURATION_MS = 500L

        @Volatile private var instance: StudioRecorder? = null

        fun get(context: Context): StudioRecorder =
            instance ?: synchronized(this) {
                instance ?: StudioRecorder(context).also { instance = it }
            }
    }
}
