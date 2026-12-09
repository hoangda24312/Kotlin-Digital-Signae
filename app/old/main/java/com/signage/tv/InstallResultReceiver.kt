package com.signage.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log

/**
 * Nhận kết quả từ PackageInstaller.
 *  - PENDING_USER_ACTION: mở hộp thoại "Cài đặt" của hệ thống (đây là lần bấm xác nhận duy nhất).
 *  - SUCCESS: app sẽ bị thay bằng bản mới và được BootReceiver mở lại (MY_PACKAGE_REPLACED).
 *  - còn lại: báo lỗi lên màn hình qua [listener].
 */
class InstallResultReceiver : BroadcastReceiver() {

    companion object {
        /** MainActivity gắn vào khi chạy, gỡ khi đóng. (thành công?, thông báo) */
        @Volatile var listener: ((Boolean, String) -> Unit)? = null
    }

    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
        Log.i("SIGNAGE", "Kết quả cài đặt: status=$status $msg")

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm: Intent? =
                    if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try { context.startActivity(confirm) } catch (e: Exception) {
                        listener?.invoke(false, "Không mở được hộp thoại cài đặt: ${e.message}")
                    }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> listener?.invoke(true, "")
            PackageInstaller.STATUS_FAILURE_ABORTED -> listener?.invoke(false, "Đã hủy cài đặt")
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                listener?.invoke(false, "APK không tương thích (thường do ký bằng khóa khác bản đang cài). $msg")
            else -> listener?.invoke(false, "Cài đặt thất bại (mã $status). $msg")
        }
    }
}
