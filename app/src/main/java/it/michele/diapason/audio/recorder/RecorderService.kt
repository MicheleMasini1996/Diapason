package it.michele.diapason.audio.recorder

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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Lets a recording continue with the screen off. Android only allows the microphone in the
 * background for a foreground service of type "microphone", with a visible notification.
 */
class RecorderService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var engine: RecorderEngine
    private var watching = false

    override fun onCreate() {
        super.onCreate()
        engine = RecorderEngine.get(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.notif_rec_channel), NotificationManager.IMPORTANCE_LOW).apply {
                description = getString(R.string.notif_rec_channel_desc)
                setShowBadge(false)
            },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                engine.stopRecording()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                if (engine.state.value.paused) engine.resume() else engine.pause()
                return START_NOT_STICKY
            }
        }
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, buildNotification(paused = false),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
        )
        if (!engine.state.value.recording) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!watching) {
            watching = true
            scope.launch {
                engine.state.map { it.recording to it.paused }.distinctUntilChanged().collect { (recording, paused) ->
                    if (!recording) {
                        ServiceCompat.stopForeground(this@RecorderService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(paused))
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguage.wrap(base))

    private fun buildNotification(paused: Boolean): Notification {
        fun action(action: String, code: Int) = PendingIntent.getService(
            this, code, Intent(this, RecorderService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(if (paused) R.string.notif_rec_title_paused else R.string.notif_rec_title))
            .setContentText(getString(R.string.notif_rec_text))
            // The chronometer counts from "now minus what is already recorded".
            .setUsesChronometer(!paused)
            .setWhen(System.currentTimeMillis() - engine.recordedMs())
            .setShowWhen(!paused)
            .setContentIntent(open)
            .addAction(0, getString(if (paused) R.string.notif_rec_resume else R.string.notif_rec_pause), action(ACTION_PAUSE, 1))
            .addAction(0, getString(R.string.notif_rec_stop), action(ACTION_STOP, 2))
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "recorder"
        private const val NOTIFICATION_ID = 43
        private const val ACTION_STOP = "it.michele.diapason.recorder.STOP"
        private const val ACTION_PAUSE = "it.michele.diapason.recorder.PAUSE"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, RecorderService::class.java))
        }
    }
}
