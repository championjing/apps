package com.xuanyuan.audiorec

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RecordingService : Service() {

    companion object {
        const val ACTION_START = "com.xuanyuan.audiorec.START"
        const val ACTION_STOP = "com.xuanyuan.audiorec.STOP"
        const val CHANNEL_ID = "recording"
        const val NOTIF_ID = 1

        @Volatile var recording = false
            private set
        @Volatile var lastInfo = ""
            private set

        init {

        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start()
            ACTION_STOP -> stop()
        }
        return START_NOT_STICKY
    }

    private fun start() {
        if (recording) return // 防重入：录音中忽略重复 START
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID, "录音", NotificationManager.IMPORTANCE_LOW
            )
        )
        startForeground(NOTIF_ID, buildNotification())

        val name = "REC_" + SimpleDateFormat(
            "yyyyMMdd_HHmmss", Locale.US
        ).format(Date()) + ".wav"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "audio/wav")
            put(
                MediaStore.Downloads.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS + "/录音"
            )
        }
        val uri = contentResolver.insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
        )
        if (uri == null) {
            lastInfo = "[ERR] MediaStore insert 失败"
            finish()
            return
        }
        val pfd = contentResolver.openFileDescriptor(uri, "rw")
        if (pfd == null) {
            lastInfo = "[ERR] 打开文件描述符失败"
            finish()
            return
        }
        val info = NativeBridge.startRecording(pfd.detachFd())
        lastInfo = info
        recording = info.startsWith("OK")
        if (!recording) finish()
    }

    private fun stop() {
        lastInfo = NativeBridge.stopRecording()
        finish()
    }

    private fun finish() {
        recording = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun buildNotification(): Notification {
        val pi = android.app.PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            android.app.PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("正在录音")
            .setContentText("48kHz / 24bit")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }
}
