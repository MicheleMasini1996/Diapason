package it.michele.diapason

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.RadioButtonChecked
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import it.michele.diapason.audio.player.PlaybackService
import it.michele.diapason.library.IncomingAudio
import it.michele.diapason.ui.library.LibraryScreen
import it.michele.diapason.ui.metronome.MetronomeScreen
import it.michele.diapason.ui.recorder.RecorderScreen
import it.michele.diapason.ui.settings.SettingsScreen
import it.michele.diapason.ui.theme.DiapasonTheme
import it.michele.diapason.ui.tuner.TunerScreen
import it.michele.diapason.ui.voice.VoiceScreen
import kotlinx.coroutines.flow.MutableStateFlow

enum class Tab(val label: String, val icon: ImageVector) {
    TUNER("Accordatore", Icons.Outlined.GraphicEq),
    VOICE("Voce", Icons.Outlined.Mic),
    METRONOME("Metronomo", Icons.Outlined.Timer),
    LIBRARY("Libreria", Icons.Outlined.LibraryMusic),
    RECORDER("Registra", Icons.Outlined.RadioButtonChecked),
}

class MainActivity : ComponentActivity() {

    private var controller: ListenableFuture<MediaController>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) receiveAudio(intent)
        setContent { DiapasonTheme { AppRoot() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receiveAudio(intent)
    }

    override fun onStart() {
        super.onStart()
        // Binding a controller starts the playback service, which handles background playback
        // and the media notification.
        controller = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java)))
            .buildAsync()
    }

    override fun onStop() {
        controller?.let(MediaController::releaseFuture)
        controller = null
        super.onStop()
    }

    /** Audio opened or shared from another app goes to the library. */
    private fun receiveAudio(intent: Intent?) {
        val uris = when (intent?.action) {
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            else -> emptyList()
        }
        if (uris.isNotEmpty()) {
            IncomingAudio.offer(uris)
            pendingTab.value = Tab.LIBRARY
        }
    }

    companion object {
        /** Tab to show next, set when another app sends us audio. */
        val pendingTab = MutableStateFlow<Tab?>(null)
    }
}

@Composable
private fun AppRoot() {
    var tab by rememberSaveable { mutableStateOf(Tab.TUNER) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    val requestedTab by MainActivity.pendingTab.collectAsStateWithLifecycle()
    LaunchedEffect(requestedTab) {
        requestedTab?.let {
            tab = it
            settingsOpen = false
            MainActivity.pendingTab.value = null
        }
    }
    val openSettings = { settingsOpen = true }

    BackHandler(enabled = settingsOpen) { settingsOpen = false }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (!settingsOpen) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Tab.entries.forEach { t ->
                        NavigationBarItem(
                            selected = tab == t,
                            onClick = { tab = t },
                            icon = { Icon(t.icon, contentDescription = null) },
                            label = { Text(t.label, maxLines = 1, style = MaterialTheme.typography.labelSmall) },
                            colors = NavigationBarItemDefaults.colors(
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                            ),
                        )
                    }
                }
            }
        },
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            if (settingsOpen) {
                SettingsScreen(onBack = { settingsOpen = false })
            } else {
                AnimatedContent(
                    targetState = tab,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "tab",
                ) { current ->
                    when (current) {
                        Tab.TUNER -> TunerScreen(openSettings)
                        Tab.VOICE -> VoiceScreen(openSettings)
                        Tab.METRONOME -> MetronomeScreen(openSettings)
                        Tab.LIBRARY -> LibraryScreen(openSettings)
                        Tab.RECORDER -> RecorderScreen(openSettings)
                    }
                }
            }
        }
    }
}
