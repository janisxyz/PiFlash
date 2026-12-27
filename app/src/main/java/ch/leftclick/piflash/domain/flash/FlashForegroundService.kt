package ch.leftclick.piflash.domain.flash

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
import androidx.core.content.ContextCompat
import ch.leftclick.piflash.MainActivity
import ch.leftclick.piflash.domain.model.FlashPhase
import ch.leftclick.piflash.domain.model.FlashProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground shell around [FlashSession]: notification (progress + cancel),
 * wakelock, and process protection. It does not own the write — the
 * Application-scoped session does — so this service only observes session
 * state and stops itself on terminal states.
 *
 * START_NOT_STICKY and a no-active-session self-stop: if the process dies
 * mid-flash the system must not resurrect a zombie "Writing SD card"
 * service; the persisted session marker reports the interruption instead.
 */
class FlashForegroundService : Service() {

    private val session: FlashSession get() = FlashSession.get(this)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var wakeLock: PowerManager.WakeLock? = null
    private var wakeLockAcquiredAtMs = 0L
    private var observing = false
    private var runToken = 0L
    private var foregroundStarted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                session.cancel()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }

        if (!session.isFlashing.value) {
            // Restarted with no live flash (e.g. after process death):
            // never sit in the foreground pretending to write.
            if (session.interrupted.value) {
                postResultNotification(
                    title = "Flash interrupted",
                    text = session.progress.value.message
                )
            }
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            val notification = buildProgressNotification(session.progress.value)
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (t: Throwable) {
            // Surfaced to the session, which aborts before touching the card
            // instead of flashing without protection.
            session.onForegroundServiceFailed(t.message ?: t.javaClass.simpleName)
            stopSelf()
            return START_NOT_STICKY
        }
        foregroundStarted = true
        runToken = session.onForegroundServiceStarted()
        acquireWakeLock()
        startObserving()
        return START_NOT_STICKY
    }

    private fun startObserving() {
        if (observing) return
        observing = true
        scope.launch {
            session.progress.collect { p ->
                when (p.phase) {
                    FlashPhase.SUCCESS, FlashPhase.FAILED, FlashPhase.CANCELLED -> {
                        postResultNotification(
                            title = when (p.phase) {
                                FlashPhase.SUCCESS -> "Flash complete"
                                FlashPhase.CANCELLED -> "Flash cancelled"
                                else -> "Flash failed"
                            },
                            text = resultText(p)
                        )
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                    FlashPhase.IDLE -> {
                        // Reset raced ahead of the terminal state; nothing
                        // is running, so don't linger in the foreground.
                        if (!session.isFlashing.value) {
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                        }
                    }
                    else -> {
                        renewWakeLockIfStale()
                        if (foregroundStarted) {
                            runCatching {
                                getSystemService(NotificationManager::class.java)
                                    ?.notify(NOTIF_ID, buildProgressNotification(p))
                            }
                        }
                    }
                }
            }
        }
        // Wakelock renewal independent of progress cadence: a slow reader
        // or a long configure phase must not outlive the lock.
        scope.launch {
            while (isActive) {
                delay(WAKE_LOCK_RENEW_INTERVAL_MS)
                if (session.isFlashing.value) acquireWakeLock()
            }
        }
    }

    private fun resultText(p: FlashProgress): String = when (p.phase) {
        FlashPhase.SUCCESS -> p.summary?.let {
            "${it.imageName} written to ${it.deviceName}. Safe to remove the card."
        } ?: "Safe to remove the card."
        else -> p.message.ifBlank { "The card may be incomplete — flash it again." }
    }

    private fun buildProgressNotification(p: FlashProgress): Notification {
        val percent = if (p.totalBytes > 0) {
            ((p.bytesWritten * 100) / p.totalBytes).toInt().coerceIn(0, 100)
        } else {
            null
        }
        val title = when (p.phase) {
            FlashPhase.PREPARING -> "PiFlash — preparing"
            FlashPhase.WRITING -> "PiFlash — writing SD card" +
                (percent?.let { " · $it%" } ?: "")
            FlashPhase.SYNCING -> "PiFlash — flushing to card"
            FlashPhase.CONFIGURING -> "PiFlash — writing first-boot config"
            FlashPhase.VERIFYING -> "PiFlash — verifying"
            else -> "PiFlash — flashing"
        }
        val cancelIntent = PendingIntent.getService(
            this,
            REQUEST_CANCEL,
            Intent(this, FlashForegroundService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle(title)
            .setContentText(p.message.ifBlank { "Keep the card plugged in" })
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(launchPendingIntent())
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setProgress(100, percent ?: 0, percent == null)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Cancel flash",
                cancelIntent
            )
            .build()
    }

    private fun postResultNotification(title: String, text: String) {
        ensureChannels(this)
        val notification = NotificationCompat.Builder(this, RESULT_CHANNEL)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setAutoCancel(true)
            .setContentIntent(launchPendingIntent())
            .build()
        // Dropped silently by the system if POST_NOTIFICATIONS is denied.
        runCatching {
            getSystemService(NotificationManager::class.java)
                ?.notify(RESULT_NOTIF_ID, notification)
        }
    }

    private fun launchPendingIntent(): PendingIntent =
        PendingIntent.getActivity(
            this,
            REQUEST_LAUNCH,
            Intent(this, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun acquireWakeLock() {
        val lock = wakeLock ?: (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "piflash:flash")
            .apply { setReferenceCounted(false) }
            .also { wakeLock = it }
        // Non-reference-counted: re-acquiring extends the timeout, which is
        // how long flashes renew instead of expiring mid-write.
        runCatching { lock.acquire(WAKE_LOCK_TIMEOUT_MS) }
        wakeLockAcquiredAtMs = System.currentTimeMillis()
    }

    private fun renewWakeLockIfStale() {
        if (System.currentTimeMillis() - wakeLockAcquiredAtMs >= WAKE_LOCK_RENEW_INTERVAL_MS) {
            acquireWakeLock()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        runCatching { wakeLock?.release() }
        wakeLock = null
        foregroundStarted = false
        observing = false
        session.onForegroundServiceStopped(runToken)
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "piflash_flash"
        private const val RESULT_CHANNEL = "piflash_flash_result"
        private const val NOTIF_ID = 41
        private const val RESULT_NOTIF_ID = 42
        private const val REQUEST_LAUNCH = 0
        private const val REQUEST_CANCEL = 1
        private const val ACTION_STOP = "ch.leftclick.piflash.STOP_FLASH_SERVICE"
        private const val ACTION_CANCEL = "ch.leftclick.piflash.CANCEL_FLASH"
        private const val WAKE_LOCK_TIMEOUT_MS = 30 * 60 * 1000L
        private const val WAKE_LOCK_RENEW_INTERVAL_MS = 10 * 60 * 1000L

        private fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Flashing", NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                    description = "Progress while writing the SD card"
                }
            )
            nm.createNotificationChannel(
                NotificationChannel(
                    RESULT_CHANNEL,
                    "Flash results",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Completion, failure and interruption notices"
                }
            )
        }

        /**
         * Failure is returned, never swallowed: the session aborts the
         * flash if the foreground service cannot start.
         */
        fun start(context: Context): Result<Unit> {
            val app = context.applicationContext
            return runCatching {
                ContextCompat.startForegroundService(
                    app,
                    Intent(app, FlashForegroundService::class.java)
                )
                Unit
            }
        }

        /** stopService(), not startService() (background-restricted). */
        fun stop(context: Context): Boolean {
            val app = context.applicationContext
            return runCatching {
                app.stopService(Intent(app, FlashForegroundService::class.java))
            }.getOrDefault(false)
        }
    }
}
