package it.michele.diapason

import android.content.ComponentName
import android.content.Context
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
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Piano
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.sp
import androidx.annotation.StringRes
import it.michele.diapason.data.AppLanguage
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import it.michele.diapason.audio.player.PlaybackService
import it.michele.diapason.library.IncomingAudio
import it.michele.diapason.library.IncomingDocuments
import it.michele.diapason.ui.library.LibraryScreen
import it.michele.diapason.ui.metronome.MetronomeScreen
import it.michele.diapason.ui.piano.PianoScreen
import it.michele.diapason.ui.settings.SettingsScreen
import it.michele.diapason.ui.theme.DiapasonTheme
import it.michele.diapason.ui.tuner.TunerScreen
import it.michele.diapason.ui.voice.VoiceScreen
import kotlinx.coroutines.flow.MutableStateFlow

enum class Tab(@StringRes val label: Int, val icon: ImageVector) {
    TUNER(R.string.tab_tuner, Icons.Outlined.GraphicEq),
    VOICE(R.string.tab_voice, Icons.Outlined.Mic),
    PIANO(R.string.tab_piano, Icons.Outlined.Piano),
    METRONOME(R.string.tab_metronome, Icons.Outlined.Timer),
    LIBRARY(R.string.tab_library, Icons.Outlined.LibraryMusic),
}

class MainActivity : ComponentActivity() {

    private var controller: ListenableFuture<MediaController>? = null

    // On Android 12 and older the language chosen in the app is applied here (13+ does it itself).
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLanguage.wrap(newBase))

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

    /** Audio or PDFs opened or shared from another app go to the library. */
    private fun receiveAudio(intent: Intent?) {
        val uris = when (intent?.action) {
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            else -> emptyList()
        }
        if (uris.isEmpty()) return
        val isPdf = intent?.type == "application/pdf" || uris.all { contentResolver.getType(it) == "application/pdf" }
        if (isPdf) IncomingDocuments.offer(uris) else IncomingAudio.offer(uris)
        pendingTab.value = Tab.LIBRARY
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
                            label = {
                                // With five tabs a long name ("Accordatore") may not fit a narrow
                                // phone: it then gets a little smaller instead of being cut.
                                val style = MaterialTheme.typography.labelSmall
                                Text(
                                    stringResource(t.label),
                                    maxLines = 1,
                                    style = style,
                                    autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = style.fontSize, stepSize = 0.25.sp),
                                )
                            },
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
                .padding(padding)
                // The room of the bars is taken: a page that makes room for the keyboard adds only the rest.
                .consumeWindowInsets(padding),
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
                        Tab.PIANO -> PianoScreen(openSettings)
                        Tab.METRONOME -> MetronomeScreen(openSettings)
                        Tab.LIBRARY -> LibraryScreen(openSettings)
                    }
                }
            }
        }
    }
}
