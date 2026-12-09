package com.signage.tv

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Cập nhật app từ xa (OTA): tải APK từ link trong bảng app_releases -> kiểm tra SHA-256 và nội dung APK
 * -> cài bằng PackageInstaller. Mọi hàm là BLOCKING: gọi trong Dispatchers.IO.
 *
 * Lưu ý Android: cài đè app luôn cần người dùng bấm "Cài đặt" một lần trên hộp thoại hệ thống
 * (trừ khi máy là Device Owner / root). Đó chính là bước "bấm cập nhật" duy nhất, không cần USB.
 */
class Updater(private val ctx: Context, client: OkHttpClient) {

    private val dl = client.newBuilder()
        .readTimeout(60, TimeUnit.SECONDS).callTimeout(0, TimeUnit.SECONDS).build()
    private val dir = File(ctx.cacheDir, "ota")

    private val pkgInfo: PackageInfo get() = ctx.packageManager.getPackageInfo(ctx.packageName, 0)

    /** versionCode của bản đang chạy (lấy từ chính app, không cần sửa tay trong Config). */
    val versionCode: Long by lazy { PackageInfoCompat.getLongVersionCode(pkgInfo) }

    /** Chuỗi gửi lên cột device_status.app_version, ví dụ "1.0.2 (3)". */
    val versionLabel: String by lazy { "${pkgInfo.versionName ?: "?"} ($versionCode)" }

    fun isNewer(ota: Ota): Boolean = ota.versionCode > versionCode

    /** Xóa APK đã tải (gọi lúc khởi động; sau khi cập nhật xong file cũ không còn cần). */
    fun cleanup() { try { dir.deleteRecursively() } catch (_: Exception) {} }

    /**
     * Tải APK về cache, kiểm tra toàn vẹn. Ném IOException (message tiếng Việt, hiển thị được) nếu có lỗi.
     * onProgress được gọi từ luồng IO với 0..100 mỗi khi % đổi.
     */
    fun download(ota: Ota, onProgress: (Int) -> Unit): File {
        if (!ota.apkUrl.startsWith("https://", ignoreCase = true)) throw IOException("Link APK phải bắt đầu bằng https://")
        val expected = ota.sha256.trim()
        if (!Regex("[0-9a-fA-F]{64}").matches(expected)) throw IOException("sha256 trong bảng app_releases không hợp lệ")

        dir.deleteRecursively()
        dir.mkdirs()
        val apk = File(dir, "update-${ota.versionCode}.apk")
        val md = MessageDigest.getInstance("SHA-256")
        try {
            dl.newCall(Request.Builder().url(ota.apkUrl).build()).execute().use { r ->
                if (!r.isSuccessful) throw IOException("Tải APK lỗi HTTP ${r.code}")
                val body = r.body ?: throw IOException("Server trả về nội dung rỗng")
                val total = body.contentLength()
                var done = 0L
                var lastPct = -1
                body.byteStream().use { input ->
                    apk.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            md.update(buf, 0, n)
                            done += n
                            if (total > 0) {
                                val pct = (done * 100 / total).toInt()
                                if (pct != lastPct) { lastPct = pct; onProgress(pct) }
                            }
                        }
                    }
                }
            }

            val got = md.digest().joinToString("") { "%02x".format(it) }
            if (!got.equals(expected, ignoreCase = true)) throw IOException("SHA-256 không khớp: file tải về lỗi hoặc sai file")

            // Chặn lỗi nhập DB: sai app / sai version_code sẽ làm TV báo "có bản mới" mãi sau khi cài.
            val info = ctx.packageManager.getPackageArchiveInfo(apk.path, 0)
                ?: throw IOException("File tải về không phải APK hợp lệ")
            if (info.packageName != ctx.packageName) throw IOException("APK thuộc app khác (${info.packageName})")
            val code = PackageInfoCompat.getLongVersionCode(info)
            if (code != ota.versionCode) throw IOException("version_code trong DB (${ota.versionCode}) khác APK thật ($code)")
            return apk
        } catch (e: Exception) {
            apk.delete()
            throw e
        }
    }

    /** Đưa APK cho PackageInstaller. Kết quả trả về qua InstallResultReceiver. */
    fun install(apk: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        // Android 12+: nếu hệ thống cho phép (app đã được cài bởi chính installer này) thì cài không cần hỏi.
        if (Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite("update.apk", 0, apk.length()).use { out ->
                        input.copyTo(out)
                        session.fsync(out)
                    }
                }
                val intent = Intent(ctx, InstallResultReceiver::class.java)
                // Hệ thống phải gắn thêm extra vào intent này nên PendingIntent cần MUTABLE (Android 12+).
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                val pending = PendingIntent.getBroadcast(ctx, id, intent, flags)
                session.commit(pending.intentSender)
            }
        } catch (e: Exception) {
            try { installer.abandonSession(id) } catch (_: Exception) {}
            throw e
        }
    }
}
