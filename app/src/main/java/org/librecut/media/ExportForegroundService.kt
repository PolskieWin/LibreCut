package org.librecut.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import org.librecut.R

class ExportForegroundService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        ensureChannel(this)
        val notification = buildNotification(this, intent?.getIntExtra(EXTRA_PROGRESS, 0) ?: 0, intent?.getStringExtra(EXTRA_LABEL) ?: "Exporting video")
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM -> {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            }
            else -> startForeground(NOTIFICATION_ID, notification)
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    companion object {
        const val CHANNEL_ID = "librecut_export"
        const val NOTIFICATION_ID = 4001
        const val EXTRA_PROGRESS = "progress"
        const val EXTRA_LABEL = "label"
        const val ACTION_STOP = "org.librecut.STOP_EXPORT_FGS"

        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val mgr = context.getSystemService(NotificationManager::class.java)
                if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
                    val ch = NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.export_channel_name),
                        NotificationManager.IMPORTANCE_LOW,
                    )
                    ch.description = context.getString(R.string.export_channel_desc)
                    mgr.createNotificationChannel(ch)
                }
            }
        }

        fun buildNotification(context: Context, progress: Int, label: String): Notification {
            ensureChannel(context)
            return Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_export)
                .setContentTitle("LibreCut")
                .setContentText(label)
                .setProgress(100, progress.coerceIn(0, 100), false)
                .setOngoing(true)
                .build()
        }

        fun updateProgressNotification(context: Context, progress: Int, label: String) {
            runCatching {
                val mgr = context.getSystemService(NotificationManager::class.java)
                mgr.notify(NOTIFICATION_ID, buildNotification(context, progress, label))
            }
        }
    }
}
