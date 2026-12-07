package com.signage.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat

/**
 * Foreground service giữ app ổn định trên Android 10+ và hỗ trợ mở lại MainActivity sau khi boot.
 */
class KeepAliveService : Service() {

    private val handler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pendingLaunch = PendingIntent.getActivity(
            this,
            9003,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val bringToFront = intent?.getBooleanExtra(EXTRA_BRING_TO_FRONT, false) == true
        val notifBuilder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("SignageTV đang hoạt động")
            .setContentText("Đang giữ trình phát quảng cáo chạy liên tục")
            .setOngoing(true)
            .setPriority(if (bringToFront) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pendingLaunch)

        if (bringToFront) {
            notifBuilder.setFullScreenIntent(pendingLaunch, true)
        }

        val notification: Notification = notifBuilder.build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }

        if (bringToFront) {
            handler.postDelayed({
                runCatching { startActivity(launchIntent) }
            }, 1_200L)
        }

        return START_STICKY
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "Trình phát SignageTV",
                    NotificationManager.IMPORTANCE_LOW,
                )
                nm.createNotificationChannel(ch)
            }
        }
    }

    companion object {
        private const val CHANNEL_ID = "signage_keep_alive"
        private const val NOTIF_ID = 1001
        private const val EXTRA_BRING_TO_FRONT = "bring_to_front"

        fun start(context: Context, bringToFront: Boolean = false) {
            val i = Intent(context, KeepAliveService::class.java)
                .putExtra(EXTRA_BRING_TO_FRONT, bringToFront)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i)
            } else {
                context.startService(i)
            }
        }
    }
}
