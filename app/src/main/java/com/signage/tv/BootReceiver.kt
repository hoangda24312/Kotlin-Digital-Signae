package com.signage.tv

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Log

/**
 * Tự mở lại app khi:
 *  - Box bật nguồn / mất điện có lại (BOOT_COMPLETED, LOCKED_BOOT_COMPLETED, QUICKBOOT_POWERON)
 *  - App vừa cập nhật OTA xong (MY_PACKAGE_REPLACED)
 *
 * Kết hợp 3 lớp để vượt qua hạn chế Android 10+ (Background Activity Launch) trên box các hãng:
 *  1) Nếu có quyền SYSTEM_ALERT_WINDOW (hoặc < Android 10): startActivity trực tiếp
 *  2) Khởi chạy KeepAliveService (Foreground Service) để kéo MainActivity lên bằng FullScreenIntent
 *  3) Đặt AlarmManager dự phòng sau 8 giây phòng trường hợp box vendor boot chậm
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        Log.i("SIGNAGE", "BootReceiver nhận sự kiện: $action")

        val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || Settings.canDrawOverlays(context)
        if (canOverlay) {
            try {
                val launch = Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    putExtra("from_boot", action)
                }
                context.startActivity(launch)
            } catch (e: Exception) {
                Log.w("SIGNAGE", "startActivity trực tiếp từ BootReceiver thất bại: $e")
            }
        }

        KeepAliveService.start(context, bringToFront = !canOverlay)
        scheduleSafetyLaunch(context, delayMs = 8_000L)
    }

    private fun scheduleSafetyLaunch(context: Context, delayMs: Long) {
        val launch = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pi = PendingIntent.getActivity(
            context,
            9002,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        try {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + delayMs, pi)
        } catch (_: Exception) {
            am.set(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + delayMs, pi)
        }
    }
}
