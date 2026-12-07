package com.signage.tv

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.random.Random

class Storage(private val context: Context, private val client: OkHttpClient) {

    private val prefs = context.getSharedPreferences("signage_prefs", Context.MODE_PRIVATE)
    private val mediaDir = File(context.filesDir, "media").apply { mkdirs() }
    private val scheduleFile = File(context.filesDir, "schedules_cache.json")

    val deviceId: String by lazy {
        prefs.getString(KEY_DEVICE_ID, null) ?: generateDeviceCode().also {
            prefs.edit().putString(KEY_DEVICE_ID, it).apply()
        }
    }

    fun isApproved(): Boolean = prefs.getBoolean(KEY_APPROVED, false)
    fun setApproved(v: Boolean) = prefs.edit().putBoolean(KEY_APPROVED, v).apply()

    fun saveOrgTimezone(tz: String) = prefs.edit().putString(KEY_TIMEZONE, tz).apply()
    fun loadOrgTimezone(): String = prefs.getString(KEY_TIMEZONE, Config.DEFAULT_TIMEZONE) ?: Config.DEFAULT_TIMEZONE

    fun saveDisplayMode(mode: String) = prefs.edit().putString(KEY_DISPLAY_MODE, mode).apply()
    fun loadDisplayMode(): String = prefs.getString(KEY_DISPLAY_MODE, Config.DEFAULT_DISPLAY_MODE) ?: Config.DEFAULT_DISPLAY_MODE

    fun saveScheduleCache(raw: String) = runCatching { scheduleFile.writeText(raw) }.let { }
    fun loadScheduleCache(): String? = runCatching {
        if (scheduleFile.exists()) scheduleFile.readText() else null
    }.getOrNull()

    /** Dùng commit() đồng bộ vì tiến trình sắp bị kill khi crash. */
    fun savePendingCrashErrorSync(err: String) {
        prefs.edit().putString(KEY_PENDING_CRASH, err).commit()
    }

    fun consumePendingCrashError(): String? {
        val v = prefs.getString(KEY_PENDING_CRASH, null)
        if (v != null) prefs.edit().remove(KEY_PENDING_CRASH).apply()
        return v
    }

    fun recordCrashAndCheckLoopSync(windowMs: Long, threshold: Int): Boolean {
        val now = System.currentTimeMillis()
        val raw = prefs.getString(KEY_CRASH_HISTORY, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: JSONArray()
        val kept = ArrayList<Long>()
        for (i in 0 until arr.length()) {
            val t = arr.optLong(i, 0L)
            if (t in 1..now && now - t <= windowMs) kept.add(t)
        }
        kept.add(now)
        val out = JSONArray()
        kept.forEach { out.put(it) }
        prefs.edit().putString(KEY_CRASH_HISTORY, out.toString()).commit()
        return kept.size >= threshold
    }

    fun mediaPathFor(url: String, mediaType: String): File {
        val ext = when (mediaType) {
            "video" -> ".mp4"
            "image" -> ".img"
            else -> ".dat"
        }
        val hash = sha256Hex(url).take(24)
        return File(mediaDir, "$hash$ext")
    }

    fun download(url: String, dest: File): Boolean {
        val tmp = File(dest.parentFile, "${dest.name}.part")
        return try {
            val req = Request.Builder().url(url).build()
            client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) {
                    ErrorReporter.report("DOWNLOAD", "HTTP ${r.code} khi tải ${dest.name}")
                    return false
                }
                val body = r.body ?: return false
                FileOutputStream(tmp).use { out ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                        }
                    }
                }
            }
            if (tmp.length() <= 0L) {
                tmp.delete()
                return false
            }
            if (dest.exists()) dest.delete()
            tmp.renameTo(dest)
        } catch (e: Exception) {
            tmp.delete()
            ErrorReporter.report("DOWNLOAD", "${e.javaClass.simpleName}: ${e.message}")
            false
        }
    }

    fun cleanup(keep: Set<File>) {
        val keepPaths = keep.mapTo(HashSet()) { it.absolutePath }
        mediaDir.listFiles()?.forEach { f ->
            if (!f.name.endsWith(".part") && f.absolutePath !in keepPaths) {
                f.delete()
            }
        }
    }

    private fun generateDeviceCode(): String {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        fun block() = (1..4).map { chars[Random.nextInt(chars.length)] }.joinToString("")
        return "${block()}-${block()}"
    }

    private fun sha256Hex(s: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_APPROVED = "approved"
        private const val KEY_TIMEZONE = "org_timezone"
        private const val KEY_DISPLAY_MODE = "display_mode"
        private const val KEY_PENDING_CRASH = "pending_crash_error"
        private const val KEY_CRASH_HISTORY = "crash_history"
    }
}
