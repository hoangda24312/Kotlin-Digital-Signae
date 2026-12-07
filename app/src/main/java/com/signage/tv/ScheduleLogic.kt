package com.signage.tv

/**
 * Chọn lịch đang áp dụng theo giờ server & múi giờ tổ chức (ServerClock).
 * Thứ tự trong danh sách quyết định lịch nào thắng khi trùng khung giờ.
 */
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
        start > end -> now >= start || now < end
        else -> false
    }

    fun nowSec(): Int = ServerClock.nowSecOfDay()

    fun today(): String = ServerClock.todayStr()

    fun pick(
        list: List<Schedule>,
        now: Int = nowSec(),
        today: String = today(),
    ): Schedule? {
        // Lưu ý: KHÔNG kiểm tra s.isActive ở đây; isActive chỉ phản ánh có TV nào đang kết nối hay không.
        for (s in list) {
            val st = toSec(s.startTime)
            val en = toSec(s.endTime)
            val sd = s.startDate
            val ed = s.endDate
            if (sd != null && ed != null) {
                if (today >= sd && today <= ed && inWindow(st, en, now)) return s
                continue
            }
            if (inWindow(st, en, now)) return s
        }
        return null
    }
}
