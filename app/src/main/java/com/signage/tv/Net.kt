package com.signage.tv

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Các lời gọi mạng thuần (blocking, gọi trong Dispatchers.IO). */
class Net(client: OkHttpClient) {
    private val quick = client.newBuilder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .callTimeout(4, TimeUnit.SECONDS)
        .build()

    fun ping(): Boolean = try {
        quick.newCall(Request.Builder().url("https://www.gstatic.com/generate_204").build()).execute()
            .use {
                ServerClock.syncFromHttpDate(it.header("Date"))
                it.code == 204 || it.code == 200
            }
    } catch (_: Exception) {
        false
    }

    fun getIp(): String? = try {
        quick.newCall(Request.Builder().url("https://api.ipify.org?format=json").build()).execute().use {
            JSONObject(it.body?.string() ?: "").getString("ip")
        }
    } catch (e: Exception) {
        Log.w("SIGNAGE", "Không lấy được IP: $e")
        null
    }

    fun checkMb(url: String): Double? = try {
        quick.newCall(Request.Builder().url(url).head().build()).execute().use { r ->
            if (!r.isSuccessful) null else r.header("Content-Length")?.toLongOrNull()?.let { it / (1024.0 * 1024.0) }
        }
    } catch (_: Exception) {
        null
    }
}
