package com.colabworkspace.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.colabworkspace.ColabWorkspaceApp
import com.colabworkspace.MainActivity
import com.colabworkspace.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** User-started, bounded client retention, not a guarantee of remote runtime execution. */
class BackgroundSessionService : Service() {
    companion object {
        const val START = "com.colabworkspace.BACKGROUND_START"
        const val STOP = "com.colabworkspace.BACKGROUND_STOP"
        private const val CHANNEL = "workspace_background_session"
        private const val ID = 41
        private const val LIMIT_MS = 2L * 60 * 60 * 1000
        private val _running = MutableStateFlow(false)
        val running = _running.asStateFlow()
    }

    private val handler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private val expire = Runnable { stopSelf() }
    private val app get() = application as ColabWorkspaceApp

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != START) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (_running.value) return START_NOT_STICKY
        try {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Background workspace", NotificationManager.IMPORTANCE_LOW)
            )
            ServiceCompat.startForeground(this, ID, notification(),
                if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:workspace").apply {
                    setReferenceCounted(false)
                    acquire(LIMIT_MS)
                }
            app.browser.setBackgroundPriority(true)
            app.diagnostics.record("background_service_started", "limit_minutes=120")
            _running.value = true
            handler.postDelayed(expire, LIMIT_MS)
        } catch (_: Exception) {
            app.diagnostics.record("background_start_failed", "service_or_wakelock_unavailable")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, BackgroundSessionService::class.java).apply {
            action = STOP
        }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Workspace background mode")
            .setContentText("Client retention only · Colab runtime may disconnect")
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "Stop", stop)
            .build()
    }

    override fun onDestroy() {
        handler.removeCallbacks(expire)
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        app.browser.setBackgroundPriority(false)
        app.diagnostics.record("background_service_stopped", "service_destroyed")
        _running.value = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
