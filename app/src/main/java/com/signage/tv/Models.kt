package com.signage.tv

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Một nội dung trong playlist. */
class Item(
    val itemId: Long,
    val mediaId: Long,
    val mediaType: String,      // "video" | "image" | "youtube"
    val url: String,
    val title: String,
    val durationSec: Double?,
    val sizeBytes: Long?,
    val position: Int,
    val resizeMode: String? = null, // "fit" | "zoom" (null = dùng cấu hình chung của tổ chức/thiết bị)
) {
    @Volatile var path: File? = null
    @Volatile var stream: Boolean = false
    @Volatile var ready: Boolean = false

    fun key(): List<Any?> = listOf(mediaId, mediaType, url, durationSec, position, resizeMode)
    val forever: Boolean get() = durationSec != null && durationSec <= 0.0
}

class Active(val scheduleId: Long, val playlistId: Long, val items: List<Item>) {
    val signature: List<Any?> get() = listOf(playlistId, items.map { it.key() })
}

class Schedule(
    val scheduleId: Long,
    val playlistId: Long,
    val startTime: String,
    val endTime: String,
    val startDate: String?,
    val endDate: String?,
    val items: List<Item>,
    /** Chỉ là cờ trạng thái: true khi có ít nhất 1 TV đang phát lịch này; không dùng làm điều kiện cho phép phát. */
    val isActive: Boolean = false,
)

data class OtaRelease(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val sha256: String,
    val mandatory: Boolean,
)

data class RuntimeConfig(
    val timezone: String?,
    val displayMode: String?, // "fit" | "zoom"
    val serverTimeMs: Long?,
    val ota: OtaRelease?,
)

private fun JSONObject.str(name: String): String? = if (!has(name) || isNull(name)) null else optString(name).takeIf { it.isNotEmpty() }
private fun JSONObject.dbl(name: String): Double? = if (!has(name) || isNull(name)) null else getDouble(name)
private fun JSONObject.lng(name: String): Long? = if (!has(name) || isNull(name)) null else getLong(name)

object Schedules {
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
                        resizeMode = row.str("resize_mode"),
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
                    isActive = o.optBoolean("is_active", false),
                )
            )
        }
        return out
    }

    fun parseRuntimeConfig(raw: String): RuntimeConfig? {
        val text = raw.trim()
        if (text.isEmpty() || text == "null") return null
        val root = when {
            text.startsWith("[") -> JSONArray(text).optJSONObject(0) ?: return null
            text.startsWith("{") -> JSONObject(text)
            else -> return null
        }
        val otaObj = root.optJSONObject("ota")
        val ota = if (otaObj != null && otaObj.has("apk_url")) {
            OtaRelease(
                versionCode = otaObj.optInt("version_code", 0),
                versionName = otaObj.optString("version_name", ""),
                apkUrl = otaObj.optString("apk_url", ""),
                sha256 = otaObj.optString("sha256", ""),
                mandatory = otaObj.optBoolean("mandatory", false),
            )
        } else null

        return RuntimeConfig(
            timezone = root.str("timezone"),
            displayMode = root.str("display_mode"),
            serverTimeMs = root.lng("server_time_ms"),
            ota = ota,
        )
    }
}
