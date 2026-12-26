package com.example.pdfreader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.PowerManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Keeps an audio export going while the app is in the background, and shows its progress. */
class ExportService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private lateinit var wake: PowerManager.WakeLock
    private var watch: Job? = null

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Saving audio", NotificationManager.IMPORTANCE_LOW))
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pdfreader:export")
        wake.setReferenceCounted(false)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == CANCEL) AudioExport.cancel()
        // A started service must enter the foreground, even if the export has ended already.
        try { startForeground(RUNNING, progress(AudioExport.state.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) }
        catch (e: IllegalStateException) { Log.w("ExportService", "Foreground start refused", e) }
        wake.acquire(7 * 60 * 60 * 1000L)
        if (watch == null) watch = scope.launch {
            AudioExport.state.map { s -> s.copy(left = null, progress = s.progress?.let { (it * 100).toInt() / 100f }) }.distinctUntilChanged().collect { s ->
                if (s.running) notifications.notify(RUNNING, progress(s))
                else {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    if (s.saved != null || s.error != null) notifications.notify(DONE, result(s))
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15 and later allow about six hours of this kind of background work a day. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        AudioExport.cancel("Android stopped the export because it ran too long in the background. Try one chapter at a time.")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun openApp() = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
        .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)

    private fun progress(s: ExportState): Notification {
        val percent = ((s.progress ?: 1f) * 100).toInt()
        val cancel = PendingIntent.getService(this, 0, Intent(this, ExportService::class.java).setAction(CANCEL), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_download).setContentTitle(s.title)
            .setContentText("Saving audio · $percent%").setProgress(100, percent, false).setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_close), "Cancel", cancel).build())
            .build()
    }

    private fun result(s: ExportState): Notification {
        val open = s.saved?.let { PendingIntent.getActivity(this, 1, AudioExport.view(it), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_download).setContentTitle(s.title)
            .setContentText(if (s.saved != null) "Audio saved in ${AudioExport.folder}" else s.error)
            .setContentIntent(open ?: openApp()).setAutoCancel(true).build()
    }

    override fun onDestroy() {
        if (wake.isHeld) wake.release()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "export"
        private const val RUNNING = 2
        private const val DONE = 3
        private const val CANCEL = "cancel"

        fun start(ctx: Context) {
            // Exports are started by the user from the app.
            runCatching { ctx.startForegroundService(Intent(ctx, ExportService::class.java)) }
                .onFailure { Log.w("ExportService", "Service not started", it) }
        }
    }
}
