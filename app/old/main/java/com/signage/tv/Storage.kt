package com.signage.tv

import android.content.Context
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/** Mã thiết bị, cờ "đã duyệt", nội dung đã tải và bản lưu của lịch. */
class Storage(ctx: Context, client: OkHttpClient) {
    private val base: File = ctx.filesDir
    private val media = File(base, "media").apply { mkdirs() }
    private val idFile = File(base, "uuid.txt")
    private val approvedFlag = File(base, "approved.flag")
    private val scheduleCache = File(base, "schedules.json")
    private val dl = client.newBuilder().readTimeout(60, TimeUnit.SECONDS).callTimeout(0, TimeUnit.SECONDS).build()

    /** Dạng XXXX-XXXX, bỏ ký tự dễ nhầm (0/O, 1/I). Sinh một lần rồi lưu file. */
    val deviceId: String by lazy {
        val saved = try { idFile.readText().trim() } catch (e: Exception) { "" }
        if (saved.isNotEmpty()) saved else {
            val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
            val rnd = SecureRandom()
            val code = (1..8).map { alphabet[rnd.nextInt(alphabet.length)] }.joinToString("")
            val id = "${code.substring(0, 4)}-${code.substring(4)}"
            idFile.writeText(id)
            id
        }
    }

    // ---- cờ đã duyệt: có cờ thì mất mạng vẫn phát nội dung đã lưu
    fun setApproved(on: Boolean) {
        try { if (on) approvedFlag.createNewFile() else approvedFlag.delete() } catch (_: Exception) {}
    }
    fun isApproved(): Boolean = approvedFlag.exists()

    // ---- nội dung
    fun mediaPathFor(url: String, type: String): File {
        val md5 = MessageDigest.getInstance("MD5").digest(url.toByteArray())
            .joinToString("") { "%02x".format(it) }.substring(0, 16)
        val ext = when (type) { "video" -> ".mp4"; "image" -> ".img"; else -> ".bin" }
        return File(media, md5 + ext)
    }

    fun download(url: String, dest: File): Boolean {
        val tmp = File(dest.parentFile, dest.nameWithoutExtension + ".tmp")
        return try {
            dl.newCall(Request.Builder().url(url).build()).execute().use { r ->
                if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
                r.body!!.byteStream().use { input -> tmp.outputStream().use { input.copyTo(it, 1024 * 1024) } }
            }
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) throw java.io.IOException("Không đổi tên được file tạm")
            Log.i("SIGNAGE", "Đã lưu: ${dest.name}")
            true
        } catch (e: Exception) {
            Log.w("SIGNAGE", "Download thất bại: $e")
            tmp.delete()
            false
        }
    }

    /** Xóa file cũ / file tạm, chỉ giữ các file còn nằm trong lịch. */
    fun cleanup(keep: Set<File>) {
        media.listFiles()?.forEach { f -> if (f !in keep) try { f.delete() } catch (_: Exception) {} }
    }

    // ---- bản lưu của lịch (dùng khi mất mạng)
    fun saveScheduleCache(raw: String) {
        try {
            val tmp = File(base, "schedules.tmp")
            tmp.writeText(raw)
            if (scheduleCache.exists()) scheduleCache.delete()
            tmp.renameTo(scheduleCache)
        } catch (e: Exception) { Log.w("SIGNAGE", "Không lưu được lịch: $e") }
    }
    fun loadScheduleCache(): String? = try { scheduleCache.readText() } catch (e: Exception) { null }
}
