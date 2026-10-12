package it.michele.diapason.audio.metronome

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import it.michele.diapason.MainActivity
import it.michele.diapason.R
import it.michele.diapason.data.AppLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Keeps the metronome alive with the screen off or the app in the background, with an ongoing
 * notification (tempo, time signature and a Stop button). The sound itself comes from [MetronomeEngine].
 */
class MetronomeService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var engine: MetronomeEngine
    private var watching = false

    override fun onCreate() {
        super.onCreate()
        engine = MetronomeEngine.get(this)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // Sent by the notification button with a plain startService: no foreground call needed.
            engine.stop()
            stopSelf()
            return START_NOT_STICKY
        }
        // Android requires startForeground() soon after startForegroundService(), even if we stop.
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, buildNotification(engine.liveBpm.value, engine.settings.value),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
        )
        if (!engine.isPlaying.value) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!watching) {
            watching = true
            scope.launch {
                combine(engine.isPlaying, engine.liveBpm, engine.settings) { playing, bpm, s -> Triple(playing, bpm, s) }
                    .collect { (playing, bpm, s) ->
                        if (!playing) {
                            ServiceCompat.stopForeground(this@MetronomeService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                            stopSelf()
                        } else {
                            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(bpm, s))
                        }
                    }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiping the app away stops the metronome too: a silent-but-running metronome is confusing.
        engine.stop()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguage.wrap(base))

    private fun buildNotification(bpm: Int, s: MetronomeSettings): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, MetronomeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notif_metronome_title, bpm))
            .setContentText("${s.beatsPerBar}/${s.noteValue} · ${tempoMarking(bpm)}")
            .setContentIntent(open)
            .addAction(0, getString(R.string.common_stop), stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL_ID, getString(R.string.notif_metronome_channel), NotificationManager.IMPORTANCE_LOW).apply {
            description = getString(R.string.notif_metronome_channel_desc)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    companion object {
        private const val CHANNEL_ID = "metronome"
        private const val NOTIFICATION_ID = 42
        private const val ACTION_STOP = "it.michele.diapason.metronome.STOP"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, MetronomeService::class.java))
        }
    }
}
