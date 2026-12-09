package com.signage.tv

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Một nội dung trong playlist. Các cờ ready/stream/path do Resolver ghi, runner đọc. */
class Item(
    val itemId: Long,
    val mediaId: Long,
    val mediaType: String,      // "video" | "image" | "youtube"
    val url: String,
    val title: String,
    val durationSec: Double?,
    val sizeBytes: Long?,
    val position: Int,

) {
    @Volatile var path: File? = null
    @Volatile var stream: Boolean = false
    @Volatile var ready: Boolean = false

    fun key(): List<Any?> = listOf(mediaId, mediaType, url, durationSec, position)
    val forever: Boolean get() = durationSec != null && durationSec <= 0.0
}

//Gộp ListID và danh sách item của list thành 1 phần list
class Active(val scheduleId: Long, val playlistId: Long, val items: List<Item>) {
    val signature: List<Any?> get() = listOf(playlistId, items.map { it.key() })
}

/** Bản cập nhật app (một dòng của bảng app_releases, lấy qua get_device_runtime_config). */
class Ota(
    val versionCode: Long,
    val versionName: String,
    val apkUrl: String,
    val sha256: String,
    val mandatory: Boolean,
)

class Schedule(
    val scheduleId: Long,
    val playlistId: Long,
    val startTime: String,
    val endTime: String,
    val startDate: String?,
    val endDate: String?,
    val items: List<Item>,
)

private fun JSONObject.str(name: String): String? = if (isNull(name)) null else getString(name)
private fun JSONObject.dbl(name: String): Double? = if (isNull(name)) null else getDouble(name)
private fun JSONObject.lng(name: String): Long? = if (isNull(name)) null else getLong(name)

object Schedules {
    /** Đọc JSON trả về từ RPC get_device_schedules. Thứ tự các lịch giữ nguyên (server đã sắp xếp ưu tiên). */
    fun parse(raw: String): List<Schedule> {
        val text = raw.trim()
        if (text.isEmpty() || text == "null") return emptyList()
        val arr = JSONArray(text)
        val out = ArrayList<Schedule>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val itemsJson = if (o.isNull("items")) JSONArray() else o.getJSONArray("items")
            val items = ArrayList<Item>()
            for (j in 0 until itemsJson.length()) {
                val row = itemsJson.getJSONObject(j)
                items.add(
                    Item(
                        itemId = row.lng("item_id") ?: 0L,
                        mediaId = row.getLong("media_id"),
                        mediaType = row.getString("media_type"),
                        url = row.getString("url"),
                        title = row.str("title") ?: "",
                        durationSec = row.dbl("duration_sec"),
                        sizeBytes = row.lng("size_bytes"),
                        position = row.lng("position")?.toInt() ?: 0,
                    )
                )
            }
            items.sortWith(compareBy({ it.position }, { it.itemId }))
            out.add(
                Schedule(
                    scheduleId = o.getLong("schedule_id"),
                    playlistId = o.getLong("playlist_id"),
                    startTime = o.getString("start_time"),
                    endTime = o.getString("end_time"),
                    startDate = o.str("start_date"),
                    endDate = o.str("end_date"),
                    items = items,
                )
            )
        }
        return out
    }
}
