package com.signage.tv

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Chọn lịch đang áp dụng. Cùng quy tắc với schedule_logic.py cũ; thứ tự trong danh sách quyết định lịch nào thắng. */
object ScheduleLogic {

    fun toSec(t: String): Int {
        val p = t.split(":")
        val h = p[0].toInt()
        val m = if (p.size > 1) p[1].toInt() else 0
        val s = if (p.size > 2) p[2].toDouble().toInt() else 0
        return h * 3600 + m * 60 + s
    }

    private fun inWindow(start: Int, end: Int, now: Int): Boolean = when {
        start < end -> now in start until end
        start > end -> now >= start || now < end      // khung giờ qua nửa đêm
        else -> false
    }

    fun nowSec(): Int {
        val c = Calendar.getInstance()
        return c.get(Calendar.HOUR_OF_DAY) * 3600 + c.get(Calendar.MINUTE) * 60 + c.get(Calendar.SECOND)
    }

    fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    fun pick(list: List<Schedule>, now: Int = nowSec(), today: String = today()): Schedule? {
        for (s in list) {
            val st = toSec(s.startTime)
            val en = toSec(s.endTime)
            val sd = s.startDate
            val ed = s.endDate
            if (sd != null && ed != null) {                       // ngày đặc biệt
                if (today >= sd && today <= ed && inWindow(st, en, now)) return s
                continue                                          // ngoài khoảng ngày: bỏ qua
            }
            if (inWindow(st, en, now)) return s
        }
        return null
    }
}
