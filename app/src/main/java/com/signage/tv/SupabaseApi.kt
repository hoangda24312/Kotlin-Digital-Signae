package com.signage.tv

import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * Gọi 6 hàm RPC Supabase (PostgREST), giống Database.py cũ. Mọi hàm là BLOCKING:
 * phải gọi trong withContext(Dispatchers.IO). TV không đọc thẳng bảng nào.
 */
class SupabaseApi(private val client: OkHttpClient, private val storage: Storage? = null) {

    private val json = "application/json".toMediaType()

    private fun rpc(fn: String, body: JSONObject): String {
        val req = Request.Builder()
            .url("${Config.SUPABASE_URL}/rest/v1/rpc/$fn")
            .header("apikey", Config.SUPABASE_KEY)
            .header("Authorization", "Bearer ${Config.SUPABASE_KEY}")
            .post(body.toString().toRequestBody(json))
            .build()
        client.newCall(req).execute().use { r ->
            r.header("Date")?.let { ServerClock.syncFromHttpDate(it) }
            val s = r.body?.string() ?: ""
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}: $s")
            return s
        }
    }

    /** "approved" | "pending" | "missing" (server trả lời nhưng chưa có TV) | null (không hỏi được). */
    fun getStatus(deviceId: String): String? = try {
        val body = rpc("get_device_status", JSONObject().put("p_device_id", deviceId)).trim()
        when {
            body.isEmpty() || body == "null" || body == "[]" || body == "\"\"" -> "missing"
            body.startsWith("\"") -> body.trim('"')
            body.startsWith("[") -> {
                val first = JSONArray(body).get(0)
                when (first) {
                    is String -> first
                    is JSONObject -> first.keys().asSequence().firstOrNull()?.let { first.optString(it) } ?: "missing"
                    else -> "missing"
                }
            }
            else -> body
        }
    } catch (e: Exception) {
        Log.w("SIGNAGE", "get_status lỗi: $e")
        null
    }

    fun registerDevice(deviceId: String) {
        rpc("register_device", JSONObject().put("p_device_id", deviceId))
    }

    /** JSON thô của TOÀN BỘ lịch của nhóm. Lỗi mạng / Supabase được NÉM RA để scheduler dùng bản lưu. */
    fun getSchedulesRaw(deviceId: String): String =
        rpc("get_device_schedules", JSONObject().put("p_device_id", deviceId))

    fun heartbeat(
        deviceId: String, ip: String?, mediaId: Long?, scheduleId: Long?,
        playbackState: String?, appVersion: String?, lastError: String? = null,
    ) {
        val b = JSONObject()
            .put("p_device_id", deviceId)
            .put("p_ip", ip ?: JSONObject.NULL)
            .put("p_media_id", mediaId ?: JSONObject.NULL)
            .put("p_schedule_id", scheduleId ?: JSONObject.NULL)
            .put("p_playback_state", playbackState ?: JSONObject.NULL)
            .put("p_app_version", appVersion ?: JSONObject.NULL)
        // Chỉ gửi khi có lỗi: server chưa chạy migration mới vẫn nhận heartbeat bình thường.
        if (lastError != null) b.put("p_last_error", lastError)
        rpc("device_heartbeat", b)
    }

    /** Bản APK mới nhất đang active, hoặc null nếu chưa có. Lỗi mạng / server được NÉM RA. */
    fun getLatestOta(deviceId: String): Ota? {
        val raw = rpc("get_device_runtime_config", JSONObject().put("p_device_id", deviceId))
        val cfg = JSONObject(raw)
        if (!cfg.isNull("timezone")) {
            val tz = cfg.optString("timezone", "")
            if (tz.isNotEmpty()) {
                ServerClock.setTimezone(tz)
                storage?.saveOrgTimezone(tz)
            }
        }
        if (cfg.isNull("ota")) return null
        val o = cfg.getJSONObject("ota")
        return Ota(
            versionCode = o.getLong("version_code"),
            versionName = o.optString("version_name", o.getLong("version_code").toString()),
            apkUrl = o.getString("apk_url"),
            sha256 = o.getString("sha256"),
            mandatory = o.optBoolean("mandatory", false),
        )
    }
}
