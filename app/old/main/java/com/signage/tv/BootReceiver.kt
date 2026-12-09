package com.signage.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Bật máy / mất điện rồi có lại / vừa cập nhật xong (MY_PACKAGE_REPLACED) thì tự mở app. Android 10+ cần cấp quyền "Hiển thị trên các ứng dụng khác". */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val i = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(i)
    }
}
