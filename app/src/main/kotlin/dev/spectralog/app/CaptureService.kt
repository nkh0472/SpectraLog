package dev.spectralog.app

import dev.spectralog.R

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * Keeps microphone capture alive while the screen is off or the activity is in
 * the background. Long captures also run here via the foreground notification.
 */
class CaptureService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var recordingRequested = false
    private var foregroundActive = false
    private val observer: (AnalysisSession.State, String?) -> Unit = { state, _ ->
        if (state == AnalysisSession.State.ERROR) stopSelf()
    }
    private val triggerObserver: (TriggerPhase) -> Unit = { refreshNotification() }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(UiTheme.wrap(AppLocales.wrap(base)))
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        AnalysisSession.addObserver(observer)
        AnalysisSession.addTriggerObserver(triggerObserver)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            AnalysisSession.stopCapture()
            foregroundActive = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val recording = intent?.getBooleanExtra(EXTRA_RECORDING, false) ?: false
        recordingRequested = recording
        startForeground(1, buildNotification())
        foregroundActive = true
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SpectraLog:capture").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        AnalysisSession.startCapture(this, AppPrefs.load(this), recording)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        AnalysisSession.removeObserver(observer)
        AnalysisSession.removeTriggerObserver(triggerObserver)
        foregroundActive = false
        AnalysisSession.stopCapture()
        AnalysisSession.stopPausedReplay()
        runCatching { wakeLock?.release() }
        wakeLock = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.notification_channel_desc)
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun refreshNotification() {
        if (!foregroundActive) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.notify(NOTIFICATION_ID, buildNotification()) }
    }

    private fun buildNotification(): Notification {
        val config = AppPrefs.load(this)
        val kind = SessionStatusModel.notificationKind(
            state = AnalysisSession.state,
            recording = recordingRequested,
            triggerPhase = AnalysisSession.triggerPhase,
            config = config,
        )
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, CaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_spectrum)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(SessionStatusUi.notificationText(this, kind))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_stat_spectrum),
                    getString(R.string.notification_stop),
                    stop,
                ).build(),
            )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder.build()
    }

    companion object {
        const val ACTION_START = "dev.spectralog.action.START"
        const val ACTION_STOP = "dev.spectralog.action.STOP"
        const val EXTRA_RECORDING = "dev.spectralog.extra.RECORDING"
        const val CHANNEL_ID = "capture"
        private const val NOTIFICATION_ID = 1

        fun start(context: Context, recording: Boolean = false) {
            val intent = Intent(context, CaptureService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_RECORDING, recording)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.startService(Intent(context, CaptureService::class.java).setAction(ACTION_STOP))
        }
    }
}
