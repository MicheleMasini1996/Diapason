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
