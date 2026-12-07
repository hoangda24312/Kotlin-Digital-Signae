package com.signage.tv

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.util.Log
import kotlin.system.exitProcess

/**
 * Tự động mở lại app khi bị crash không kiểm soát (OOM, ExoPlayer native error, WebView crash...).
 * Có chống lặp vô hạn (crash loop): nếu crash >= 3 lần trong 60s thì giãn thời gian mở lại lên 30s.
 */
class CrashHandler(
    private val context: Context,
    private val storage: Storage,
    private val defaultHandler: Thread.UncaughtExceptionHandler?,
) : Thread.UncaughtExceptionHandler {

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        try {
            val summary = "${throwable.javaClass.simpleName}: ${throwable.message ?: "no message"}"
            ErrorReporter.report("CRASH(${thread.name})", summary, storage = storage, persistSync = true)

            val isLoop = storage.recordCrashAndCheckLoopSync(windowMs = 60_000L, threshold = 3)
            val delayMs = if (isLoop) 30_000L else 1_500L
            Log.e("SIGNAGE", "App crash ($summary). Tự mở lại sau ${delayMs}ms (crashLoop=$isLoop)")

            scheduleRestart(delayMs)
        } catch (e: Exception) {
            Log.e("SIGNAGE", "Lỗi trong CrashHandler: $e")
            defaultHandler?.uncaughtException(thread, throwable)
            return
        }

        Process.killProcess(Process.myPid())
        exitProcess(2)
    }

    private fun scheduleRestart(delayMs: Long) {
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
            putExtra("from_crash_recovery", true)
        }
        val flags = PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
        val pi = PendingIntent.getActivity(context, 9001, intent, flags)
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val triggerAt = System.currentTimeMillis() + delayMs

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } else {
                am.setExact(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            }
        } catch (_: SecurityException) {
            am.set(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        }
    }

    companion object {
        fun install(context: Context, storage: Storage) {
            val current = Thread.getDefaultUncaughtExceptionHandler()
            if (current is CrashHandler) return
            Thread.setDefaultUncaughtExceptionHandler(
                CrashHandler(context.applicationContext, storage, current)
            )
        }
    }
}
