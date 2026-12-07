package com.signage.tv

import android.os.SystemClock
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicReference

/**
 * Giữ giờ chuẩn từ server thay vì tin giờ RTC trên box Android rẻ tiền.
 * Dùng SystemClock.elapsedRealtime() (đơn điệu, không bị nhảy giờ khi box mất điện/sai giờ).
 */
object ServerClock {

    private data class Anchor(
        val serverUtcMs: Long,
        val elapsedMs: Long,
    )

    private val anchor = AtomicReference<Anchor?>(null)
    @Volatile private var orgTimezone: String = Config.DEFAULT_TIMEZONE

    fun setTimezone(tz: String?) {
        if (!tz.isNullOrBlank()) {
            val valid = TimeZone.getAvailableIDs().contains(tz)
            if (valid) {
                orgTimezone = tz
            } else {
                Log.w("SIGNAGE", "Múi giờ không hợp lệ: $tz, giữ $orgTimezone")
            }
        }
    }

    fun getTimezone(): String = orgTimezone

    fun hasServerSync(): Boolean = anchor.get() != null

    /** Cập nhật mốc giờ chuẩn từ server epoch UTC (ms). */
    fun syncFromServerMs(serverUtcMs: Long) {
        if (serverUtcMs < 1_700_000_000_000L) return
        anchor.set(Anchor(serverUtcMs = serverUtcMs, elapsedMs = SystemClock.elapsedRealtime()))
    }

    /** Tách giờ chuẩn từ HTTP Header "Date" của mọi response Supabase (RFC 1123). */
    fun syncFromHttpDate(httpDateHeader: String?) {
        if (httpDateHeader.isNullOrBlank()) return
        try {
            val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("GMT")
            }
            val parsed = fmt.parse(httpDateHeader) ?: return
            syncFromServerMs(parsed.time)
        } catch (_: Exception) {
            Log.w("SIGNAGE", "Không đọc được HTTP Date header: $httpDateHeader")
        }
    }

    /** Trả về UTC epoch ms hiện tại dựa trên đồng hồ đơn điệu. */
    fun nowUtcMs(): Long {
        val a = anchor.get() ?: return System.currentTimeMillis()
        val elapsedDelta = (SystemClock.elapsedRealtime() - a.elapsedMs).coerceAtLeast(0L)
        return a.serverUtcMs + elapsedDelta
    }

    /** Kiểm tra đồng hồ hiện tại có đáng tin không (có sync từ server hoặc giờ máy >= 2024). */
    fun isClockReliable(): Boolean {
        if (anchor.get() != null) return true
        return System.currentTimeMillis() >= 1_704_067_200_000L
    }

    fun orgCalendar(tz: String = orgTimezone): Calendar {
        return Calendar.getInstance(TimeZone.getTimeZone(tz)).apply {
            timeInMillis = nowUtcMs()
        }
    }

    fun nowSecOfDay(tz: String = orgTimezone): Int {
        val c = orgCalendar(tz)
        return c.get(Calendar.HOUR_OF_DAY) * 3600 +
            c.get(Calendar.MINUTE) * 60 +
            c.get(Calendar.SECOND)
    }

    fun todayStr(tz: String = orgTimezone): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone(tz)
        }
        return fmt.format(Date(nowUtcMs()))
    }
}
