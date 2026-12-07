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
 * Gọi RPC Supabase (PostgREST). Mọi hàm đều BLOCKING (gọi trong Dispatchers.IO).
 * Tự động đọc header "Date" từ mọi phản hồi HTTP để cập nhật ServerClock.
 */
class SupabaseApi(private val client: OkHttpClient) {

    private val json = "application/json".toMediaType()

    private fun rpc(fn: String, body: JSONObject): String {
        val req = Request.Builder()
            .url("${Config.SUPABASE_URL}/rest/v1/rpc/$fn")
            .header("apikey", Config.SUPABASE_KEY)
            .header("Authorization", "Bearer ${Config.SUPABASE_KEY}")
            .post(body.toString().toRequestBody(json))
            .build()
        client.newCall(req).execute().use { r ->
            ServerClock.syncFromHttpDate(r.header("Date"))
            val s = r.body?.string() ?: ""
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}: $s")
            return s
        }
    }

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

    fun getSchedulesRaw(deviceId: String): String =
        rpc("get_device_schedules", JSONObject().put("p_device_id", deviceId))

    /**
     * Lấy cấu hình runtime theo tổ chức/thiết bị (timezone, display_mode, server_time_ms, OTA).
     * Nếu server chưa chạy SQL migration mới thì bắt lỗi êm ái và trả về null (tương thích ngược).
     */
    fun getRuntimeConfig(deviceId: String): RuntimeConfig? = try {
        val raw = rpc("get_device_runtime_config", JSONObject().put("p_device_id", deviceId))
        Schedules.parseRuntimeConfig(raw)?.also { cfg ->
            cfg.serverTimeMs?.let { ServerClock.syncFromServerMs(it) }
        }
    } catch (e: Exception) {
        Log.w("SIGNAGE", "get_device_runtime_config chưa sẵn sàng hoặc lỗi: ${e.message}")
        null
    }

    fun heartbeat(
        deviceId: String,
        ip: String?,
        mediaId: Long?,
        scheduleId: Long?,
        playbackState: String?,
        appVersion: String?,
        lastError: String?,
    ) {
        val b = JSONObject()
            .put("p_device_id", deviceId)
            .put("p_ip", ip ?: JSONObject.NULL)
            .put("p_media_id", mediaId ?: JSONObject.NULL)
            .put("p_schedule_id", scheduleId ?: JSONObject.NULL)
            .put("p_playback_state", playbackState ?: JSONObject.NULL)
            .put("p_app_version", appVersion ?: JSONObject.NULL)
            .put("p_last_error", lastError ?: JSONObject.NULL)
        rpc("device_heartbeat", b)
    }
}
