package com.mixva.app.worker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat

object Notifications {
    const val CHANNEL = "export"
    fun ensureChannel(context: Context) {
        val mgr = context.getSystemService(NotificationManager::class.java)
        mgr.createNotificationChannel(NotificationChannel(CHANNEL, "导出", NotificationManager.IMPORTANCE_LOW))
    }
    fun export(context: Context): Notification =
        NotificationCompat.Builder(context, CHANNEL)
            .setContentTitle("正在导出")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .build()
}
