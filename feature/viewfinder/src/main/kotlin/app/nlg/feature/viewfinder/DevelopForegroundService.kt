package app.nlg.feature.viewfinder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import app.nlg.core.media.DevelopService
import kotlinx.coroutines.launch

/**
 * Foreground service (type media processing, before Android 15 data sync) while captures
 * are being merged and developed (`Capture.inWork > 0`) or depth and bokeh are still running afterwards. Otherwise
 * Android freezes the app in the background, and development would stand still until one comes back. The
 * notification names the number of photos; the service ends by itself at 0.
 */
class DevelopForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var started = false
    /** Last start delivered: the stop at 0 must not swallow a start that arrived in the meantime. */
    private var lastStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val develop = DevelopService.get(this)
        if (!started) {
            started = true
            runCatching { startInForeground(notification(inWork(develop).coerceAtLeast(1))) }
                .onFailure { Log.w(TAG, "Foreground not possible: ${it.message}"); stopSelf(); return START_NOT_STICKY }
            scope.launch {
                // Counted as well: depth estimation and bokeh development after the first JPEG (DevelopService.saveDepth),
                // recovery after a process death and film rolls in the lab
                combine(Capture.inWorkFlow, develop.depthInWork, develop.backgroundInWork) { a, b, c -> a + b + c }
                    .collectLatest { n ->
                        if (n <= 0) stop()
                        else getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(n))
                    }
            }
        } else {
            // Every startForegroundService needs its startForeground, also after a stop at 0 that this start overtook
            runCatching { startInForeground(notification(inWork(develop).coerceAtLeast(1))) }
                .onFailure { Log.w(TAG, "Foreground not possible: ${it.message}") }
            if (inWork(develop) <= 0) stop()  // the collector reports no new 0
        }
        return START_NOT_STICKY
    }

    private fun inWork(develop: DevelopService) =
        Capture.inWorkNow + develop.depthInWork.value + develop.backgroundInWork.value

    /** Ends the service unless a newer start arrived meanwhile (stopSelfResult with the last start). */
    private fun stop() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(lastStartId)
    }

    /** Android 14 (data sync): time budget used up; the system crashes the app if the service does not stop now. */
    override fun onTimeout(startId: Int) {
        Log.w(TAG, "Foreground time budget used up, development continues without the service")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Android 15+ (media processing, 6 h a day): as [onTimeout]. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Foreground time budget used up (type $fgsType), development continues without the service")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun startInForeground(n: Notification) {
        when {
            Build.VERSION.SDK_INT >= 35 ->
                startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
            else -> startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        }
    }

    private fun notification(count: Int): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, getString(R.string.develop_channel_name),
                NotificationManager.IMPORTANCE_LOW))
        }
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(applicationInfo.icon)
            .setContentTitle(resources.getQuantityString(R.plurals.develop_notification_title, count, count))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .build()
    }

    companion object {
        private const val TAG = "nlg.develop"
        private const val CHANNEL_ID = "develop"
        private const val NOTIFICATION_ID = 7101

        /**
         * Starts the service; if that fails (app already in the background), development continues as before
         * without it.
         */
        fun start(context: Context) {
            runCatching { context.startForegroundService(Intent(context, DevelopForegroundService::class.java)) }
                .onFailure { Log.w(TAG, "Development in the background not started: ${it.message}") }
        }
    }
}
