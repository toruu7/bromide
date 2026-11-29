package com.toruu7.openfilm.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

/**
 * Lightweight Foreground Service (shortService) active ONLY while HDR+ / GPU film development jobs
 * are running, preventing Android 14-17 from freezing or killing in-flight photo renders on screen-lock.
 */
class FilmDevelopmentService : Service() {

    companion object {
        private const val CHANNEL_ID = "openfilm_developing"
        private const val NOTIF_ID = 4101
        private const val EXTRA_PENDING = "pending_count"

        fun startForActiveQueue(context: Context, pendingCount: Int) {
            val intent = Intent(context, FilmDevelopmentService::class.java).apply {
                putExtra(EXTRA_PENDING, pendingCount)
            }
            runCatching {
                context.startForegroundService(intent)
            }
        }

        fun stopIfIdle(context: Context) {
            runCatching {
                context.stopService(Intent(context, FilmDevelopmentService::class.java))
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val pending = intent?.getIntExtra(EXTRA_PENDING, 1) ?: 1
        ensureChannel()
        val notif = buildNotification(pending)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) {
        stopSelf(startId)
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Film Development",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Active HDR+ negative and film emulation processing"
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(pending: Int): Notification {
        val label = if (pending == 1) "Developing 1 photo…" else "Developing $pending photos…"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Bromide")
            .setContentText(label)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }
}
