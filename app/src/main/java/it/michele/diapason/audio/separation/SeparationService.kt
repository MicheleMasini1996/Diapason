package it.michele.diapason.audio.separation

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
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
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Keeps the separation running with the screen off: a foreground service with a progress
 * notification and a partial wake lock (the processor must not fall asleep mid-song).
 */
class SeparationService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var manager: SeparationManager
    private var wakeLock: PowerManager.WakeLock? = null
    private var watching = false

    override fun onCreate() {
        super.onCreate()
        manager = SeparationManager.get(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.notif_sep_channel), NotificationManager.IMPORTANCE_LOW).apply {
                description = getString(R.string.notif_sep_channel_desc)
                setShowBadge(false)
            },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            manager.cancel()
            return START_NOT_STICKY
        }
        val type = if (Build.VERSION.SDK_INT >= 35) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }
        val notification = build(manager.state.value)
        if (Build.VERSION.SDK_INT >= 29) {
            // Not ServiceCompat.startForeground: androidx.core 1.17 keeps only the types it knows (up
            // to Android 14), so "media processing" (Android 15) became "none", and Android refused
            // to start the service: the app crashed at every separation.
            startForeground(NOTIFICATION_ID, notification, type)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        if (manager.state.value.step == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Diapason:separation")
                .apply { acquire(60 * 60 * 1000L) }
        }
        if (!watching) {
            watching = true
            scope.launch {
                manager.state.collect { state ->
                    if (state.step == null) {
                        ServiceCompat.stopForeground(this@SeparationService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, build(state))
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    /**
     * Android 15+ lets "media processing" run at most 6 hours a day. When the time is over it calls
     * this, and crashes the app if the service has not stopped a few seconds later: stop at once,
     * and tell the user why on the song screen.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        manager.cancel(reason = getString(R.string.sep_error_time_limit))
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        wakeLock?.takeIf { it.isHeld }?.release()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguage.wrap(base))

    private fun build(state: SeparationState): Notification {
        val (text, progress) = describe(this, state.step)
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, SeparationService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notif_sep_title))
            .setContentText(text)
            .setProgress(100, (progress * 100).roundToInt(), progress < 0)
            .setContentIntent(open)
            .addAction(0, getString(R.string.common_cancel), cancel)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "separation"
        private const val NOTIFICATION_ID = 44
        private const val ACTION_CANCEL = "it.michele.diapason.separation.CANCEL"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, SeparationService::class.java))
        }

        /** Text and progress (0..1, or −1 when unknown) for a step; shared with the song screen. */
        fun describe(context: Context, step: SeparationStep?): Pair<String, Float> = when (step) {
            is SeparationStep.DownloadingModel ->
                context.getString(R.string.sep_step_download, (step.progress * 100).roundToInt()) to step.progress
            is SeparationStep.Decoding ->
                context.getString(R.string.sep_step_decode, (step.progress * 100).roundToInt()) to step.progress
            is SeparationStep.Separating -> {
                val eta = step.remainingSeconds?.let { s ->
                    if (s >= 60) context.getString(R.string.sep_eta_minutes, (s + 30) / 60) else context.getString(R.string.sep_eta_less_minute)
                }.orEmpty()
                context.getString(R.string.sep_step_separate, (step.progress * 100).roundToInt()) + eta to step.progress
            }
            null -> "" to -1f
        }
    }
}
