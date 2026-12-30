package it.michele.diapason.library

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Audio files shared with the app from other apps ("Apri con Diapason"), waiting to be imported. */
object IncomingAudio {
    private val _uris = MutableStateFlow<List<Uri>>(emptyList())
    val uris: StateFlow<List<Uri>> = _uris.asStateFlow()

    fun offer(uris: List<Uri>) {
        if (uris.isNotEmpty()) _uris.value = _uris.value + uris
    }

    fun take(): List<Uri> = _uris.value.also { _uris.value = emptyList() }
}

/** PDFs shared with the app, waiting for the user to pick the song they belong to. */
object IncomingDocuments {
    private val _uris = MutableStateFlow<List<Uri>>(emptyList())
    val uris: StateFlow<List<Uri>> = _uris.asStateFlow()

    fun offer(uris: List<Uri>) {
        if (uris.isNotEmpty()) _uris.value = _uris.value + uris
    }

    /** The oldest waiting PDF is handled (attached or dismissed). */
    fun done() {
        _uris.value = _uris.value.drop(1)
    }
}

/** A song to open in the Library tab, and one of its takes to show there. */
data class SongRequest(val songId: String, val takeId: String?)

/** The song another tab asks the Library to open (e.g. the one of a take in the Voice list). */
object SongRequests {
    private val _request = MutableStateFlow<SongRequest?>(null)
    val request: StateFlow<SongRequest?> = _request.asStateFlow()

    fun open(songId: String, takeId: String? = null) {
        _request.value = SongRequest(songId, takeId)
    }

    fun done() {
        _request.value = null
    }
}
