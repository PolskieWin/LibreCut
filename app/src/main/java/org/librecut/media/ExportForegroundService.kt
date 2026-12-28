package org.librecut.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import org.librecut.R

class ExportForegroundService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        val progress = intent?.getIntExtra(EXTRA_PROGRESS, 0) ?: 0
        val label = intent?.getStringExtra(EXTRA_LABEL) ?: "Exporting video"
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_export)
            .setContentTitle("LibreCut")
            .setContentText(label)
            .setProgress(100, progress.coerceIn(0, 100), false)
            .setOngoing(true)
            .build()
        startForeground(NOTIFICATION_ID, notification)
        return START_NOT_STICKY
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java)
            if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.export_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                )
                ch.description = getString(R.string.export_channel_desc)
                mgr.createNotificationChannel(ch)
            }
        }
    }

    companion object {
        const val CHANNEL_ID = "librecut_export"
        const val NOTIFICATION_ID = 4001
        const val EXTRA_PROGRESS = "progress"
        const val EXTRA_LABEL = "label"
    }
}
