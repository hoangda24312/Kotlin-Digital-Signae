package com.signage.tv

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicReference

/**
 * Ghi nhận lỗi gần nhất để gửi qua device_heartbeat (không cần cắm cáp adb logcat).
 */
object ErrorReporter {

    private val latestError = AtomicReference<String?>(null)

    fun report(tag: String, detail: String, storage: Storage? = null, persistSync: Boolean = false) {
        val cleanDetail = detail.replace("\\s+".toRegex(), " ").trim().take(240)
        val ts = formatShortTime()
        val formatted = "[$ts] $tag: $cleanDetail"
        latestError.set(formatted)
        Log.e("SIGNAGE", formatted)
        if (persistSync && storage != null) {
            storage.savePendingCrashErrorSync(formatted)
        }
    }

    fun restorePendingCrash(storage: Storage) {
        val pending = storage.consumePendingCrashError()
        if (!pending.isNullOrBlank()) {
            latestError.set(pending)
        }
    }

    fun clearIfHealthy() {
        latestError.set(null)
    }

    fun current(): String? = latestError.get()

    private fun formatShortTime(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone(ServerClock.getTimezone())
        }
        return fmt.format(Date(ServerClock.nowUtcMs()))
    }
}
