package com.signage.tv

import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.random.Random

/**
 * Cập nhật ứng dụng từ xa (OTA):
 *  1) So sánh remote.versionCode > BuildConfig.VERSION_CODE
 *  2) Chờ jitter ngẫu nhiên để 50 TV không tải APK cùng lúc
 *  3) Tải APK về cacheDir/ota/ và kiểm tra SHA-256 trước khi cài
 *  4) Tự cài im lặng nếu app là Device Owner; nếu không thì mở hộp thoại cài chuẩn
 *  5) Sau khi cài xong, BootReceiver (MY_PACKAGE_REPLACED) sẽ tự mở lại SignageTV
 */
class OtaUpdater(
    private val context: Context,
    private val client: OkHttpClient,
    private val deviceId: String,
) {
    @Volatile private var updating = false
    @Volatile private var lastAttemptedVersionCode = -1

    suspend fun checkAndApplyIfNeeded(release: OtaRelease?) {
        if (release == null || updating) return
        if (release.versionCode <= Config.APP_VERSION_CODE) return
        if (release.versionCode == lastAttemptedVersionCode && !release.mandatory) return
        if (!release.apkUrl.startsWith("https://") || release.sha256.length != 64) {
            ErrorReporter.report("OTA", "Manifest OTA không hợp lệ (cần HTTPS và SHA-256 64 ký tự)")
            return
        }

        updating = true
        lastAttemptedVersionCode = release.versionCode
        try {
            val jitterMs = Random.nextLong(1_000L, Config.DOWNLOAD_JITTER_MAX_MS.coerceAtLeast(2_000L))
            Log.i("SIGNAGE", "OTA v${release.versionName}: chờ ${jitterMs}ms trước khi tải")
            delay(jitterMs)

            val otaDir = File(context.cacheDir, "ota").apply { mkdirs() }
            val apkFile = File(otaDir, "signagetv-${release.versionCode}.apk")
            val ok = withContext(Dispatchers.IO) { downloadAndVerify(release, apkFile) }
            if (!ok) return

            installApk(apkFile)
        } finally {
            updating = false
        }
    }

    private fun downloadAndVerify(release: OtaRelease, dest: File): Boolean {
        val tmp = File(dest.parentFile, "${dest.name}.part")
        return try {
            val req = Request.Builder().url(release.apkUrl).build()
            client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) {
                    ErrorReporter.report("OTA", "Tải APK thất bại HTTP ${r.code}")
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
            val actualSha = sha256File(tmp)
            if (!actualSha.equals(release.sha256, ignoreCase = true)) {
                tmp.delete()
                ErrorReporter.report("OTA", "Sai checksum SHA-256 ($actualSha != ${release.sha256})")
                return false
            }
            if (dest.exists()) dest.delete()
            tmp.renameTo(dest)
        } catch (e: Exception) {
            tmp.delete()
            ErrorReporter.report("OTA", "Lỗi tải OTA ($deviceId): ${e.message}")
            false
        }
    }

    private fun installApk(apkFile: File) {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        val isDeviceOwner = dpm?.isDeviceOwnerApp(context.packageName) == true

        if (isDeviceOwner) {
            installSilentSession(apkFile)
        } else {
            val uri: Uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
        }
    }

    private fun installSilentSession(apkFile: File) {
        try {
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            val sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                session.openWrite("package", 0, apkFile.length()).use { out ->
                    FileInputStream(apkFile).use { input ->
                        input.copyTo(out)
                    }
                    session.fsync(out)
                }
                val statusIntent = Intent(context, BootReceiver::class.java).setAction(Intent.ACTION_MY_PACKAGE_REPLACED)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val pi = PendingIntent.getBroadcast(context, sessionId, statusIntent, flags)
                session.commit(pi.intentSender)
            }
        } catch (e: Exception) {
            ErrorReporter.report("OTA", "Cài đặt PackageInstaller lỗi: ${e.message}")
        }
    }

    private fun sha256File(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
