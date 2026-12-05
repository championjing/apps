package com.xuanyuan.xiaomi15u

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import com.xuanyuan.xiaomi15u.audio.AudioCapture
import com.xuanyuan.xiaomi15u.camera.CameraRecorder
import com.xuanyuan.xiaomi15u.muxer.MovWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 录像前台服务：持有相机 + 音频 + muxer，Activity 只提供预览 Surface。
 * 这样按 Home 键后台时，录制不随 Activity 销毁而中断。
 *
 * 启动顺序（ACTION_START）：
 *   锁定档位/旋转角 → 前台通知 → MediaStore 建条目拿 fd → 启音频 → 开相机+编码器 →
 *   收到 csd(onConfig) → MovWriter.start(fd, vps,sps,pps, w,h,rotation) → 写线程落盘。
 * 停止（ACTION_STOP）：关相机 → 停音频 → MovWriter.stop（排空+写 moov）→ 发布文件。
 *
 * 状态源：本服务的 [recording] 是唯一真实状态，UI 通过 [onStateChanged] 回调同步，
 * 不再靠延时猜测（见 spec §13.5.3 问题 3）。
 */
class RecordingService : Service() {

    private var audio: AudioCapture? = null
    private var camera: CameraRecorder? = null
    private var mov: MovWriter? = null
    private var pfd: ParcelFileDescriptor? = null
    private var outUri: Uri? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    // 录制开始时锁定的参数：整段录像不变（档位、tkhd 角度、成片比例）
    private var lockedTier = CaptureProfile.Tier.FULL
    private var lockedWidth = CaptureProfile.Tier.FULL.width
    private var lockedHeight = CaptureProfile.Tier.FULL.height
    private var lockedRotationDeg = 0
    private var lockedDisplayRatio = "4:3"

    // USB 麦热插拔监听
    private var audioDeviceCallback: AudioDeviceCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start(intent)
            ACTION_STOP -> stop()
        }
        return START_NOT_STICKY
    }

    private fun start(intent: Intent?) {
        if (recording) return

        // 录制开始即锁定：档位、tkhd 角度、成片比例（整段不变）。
        // 角度由 Activity 按握持方向算好后经 extra 传入（见 spec §14.9）。
        lockedTier = CaptureProfile.tier
        // 编码帧尺寸恒等于档位尺寸（HAL 只接受列表内横版尺寸，见 spec §14.10）。
        lockedWidth = CaptureProfile.encodeWidth
        lockedHeight = CaptureProfile.encodeHeight
        lockedRotationDeg = intent?.getIntExtra(EXTRA_ROTATION, 0) ?: 0
        val swapped = kotlin.math.abs(lockedRotationDeg) % 180 == 90
        lockedDisplayRatio = CaptureProfile.ratioLabel(
            if (swapped) lockedHeight else lockedWidth,
            if (swapped) lockedWidth else lockedHeight
        )
        lastStopReason = STOP_REASON_NONE
        Log.i(TAG, "locked: tier=${lockedTier.spec} enc=${lockedWidth}x${lockedHeight} rotation=$lockedRotationDeg ratio=$lockedDisplayRatio")

        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.notification_channel_name), NotificationManager.IMPORTANCE_LOW)
        )
        startForeground(NOTIF_ID, buildNotification())

        val surface = previewSurface
        if (surface == null) { fail("预览未就绪"); return }

        // MediaStore 输出：Download/MOV/V_YYYYMMDD_HHmmss.mov
        val name = "V_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mov"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "video/quicktime")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MOV")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        if (uri == null) { fail("MediaStore insert 失败"); return }
        val fd = try {
            pfd = contentResolver.openFileDescriptor(uri, "rw")
            pfd?.fd ?: -1
        } catch (e: Exception) { fail("打开 fd 失败: ${e.message}"); return }
        if (fd < 0) { fail("fd 无效"); return }
        outUri = uri
        Log.i(TAG, "output: $name fd=$fd")

        // 1. 音频先启动（环形缓冲开始生产，pre-roll 会在首帧视频时丢弃）
        audio = AudioCapture()
        val aInfo = audio!!.start()
        Log.i(TAG, "audio start: $aInfo")
        lastInfo = aInfo
        if (!aInfo.startsWith("OK")) { fail(aInfo); return }

        // 2. 相机 + 编码器（尺寸/码率按锁定档位）
        mov = MovWriter()
        camera = CameraRecorder()
        try {
            camera!!.open(
                getSystemService(CAMERA_SERVICE) as android.hardware.camera2.CameraManager,
                surface,
                lockedWidth, lockedHeight, lockedTier.bitrate,
                onConfig = { cfg ->
                    val ok = mov?.start(
                        fd, cfg.vps, cfg.sps, cfg.pps,
                        lockedWidth, lockedHeight, lockedRotationDeg
                    ) ?: false
                    Log.i(TAG, "mov start ok=$ok (w=$lockedWidth h=$lockedHeight rot=$lockedRotationDeg)")
                    if (!ok) mainHandler.post { fail("muxer 打开失败") }
                },
                onFrame = { data, cts, key ->
                    mov?.offerVideo(MovWriter.EncodedFrame(data, cts, key))
                }
            )
        } catch (e: Exception) {
            fail("相机打开失败: ${e.message}"); return
        }

        recording = true
        recordStartMs = SystemClock.elapsedRealtime()
        registerUsbMicWatch()
        Log.i(TAG, "recording started")
        notifyState(true)
    }

    private fun stop() {
        if (!recording) { finish(); return }
        recording = false
        Log.i(TAG, "stopping recording (reason=$lastStopReason)")
        unregisterUsbMicWatch()
        // 先关相机：编码器输出线程排空剩余帧并入队（offerVideo 仍可入队）
        try { camera?.close() } catch (e: Exception) { Log.e(TAG, "camera close err", e) }
        camera = null
        // 停音频：环形缓冲不再增长，剩余数据稳定
        val aStop = audio?.stop() ?: ""
        Log.i(TAG, "audio stop: $aStop")
        audio = null
        // 排空队列 + 环形缓冲，写 moov
        try { mov?.stop() } catch (e: Exception) { Log.e(TAG, "mov stop err", e) }
        mov = null
        // 关 fd（native 写完 moov 后才关，安全）
        try { pfd?.close() } catch (_: Exception) {}
        pfd = null
        // 发布文件
        outUri?.let { uri ->
            try {
                val v = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                contentResolver.update(uri, v, null, null)
                lastFileUri = uri
            } catch (e: Exception) {
                Log.e(TAG, "publish failed", e)
            }
        }
        lastInfo = if (lastStopReason == STOP_REASON_USB_UNPLUG)
            "USB 麦已拔出 · 已自动停止并保存" else "已保存"
        notifyState(false)
        finish()
    }

    private fun fail(msg: String) {
        if (recording) {
            Log.e(TAG, "fail during record: $msg")
            lastInfo = msg
            stop()
            return
        }
        Log.e(TAG, "fail before record: $msg")
        lastInfo = msg
        unregisterUsbMicWatch()
        try { camera?.close() } catch (_: Exception) {}
        camera = null
        try { audio?.stop() } catch (_: Exception) {}
        audio = null
        try { mov?.stop() } catch (_: Exception) {}
        mov = null
        try { pfd?.close() } catch (_: Exception) {}
        pfd = null
        outUri?.let { try { contentResolver.delete(it, null, null) } catch (_: Exception) {} }
        outUri = null
        notifyState(false)
        finish()
    }

    private fun finish() {
        recording = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** USB 麦拔出 → 自动停止并保存（定案：不弹确认、不交用户决定，spec §5.3）。 */
    private fun registerUsbMicWatch() {
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                if (!recording) return
                val usbGone = removedDevices.any { dev ->
                    dev.isSource && (
                        dev.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                        dev.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                        dev.type == AudioDeviceInfo.TYPE_USB_ACCESSORY
                    )
                }
                if (usbGone) {
                    Log.i(TAG, "USB audio input removed -> auto stop & save")
                    lastStopReason = STOP_REASON_USB_UNPLUG
                    mainHandler.post { if (recording) stop() }
                }
            }
        }
        am.registerAudioDeviceCallback(cb, mainHandler)
        audioDeviceCallback = cb
    }

    private fun unregisterUsbMicWatch() {
        audioDeviceCallback?.let {
            try {
                (getSystemService(AUDIO_SERVICE) as AudioManager).unregisterAudioDeviceCallback(it)
            } catch (e: Exception) { Log.w(TAG, "unregister audio cb: ${e.message}") }
        }
        audioDeviceCallback = null
    }

    /** 状态变化推给 UI（主线程）。UI 只认这一个源，不再靠延时轮询猜。 */
    private fun notifyState(rec: Boolean) {
        val cb = onStateChanged ?: return
        mainHandler.post {
            try { cb(rec, lastInfo, lastStopReason) } catch (e: Exception) {
                Log.w(TAG, "state callback: ${e.message}")
            }
        }
    }

    private fun buildNotification(): Notification {
        val pi = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.recording_title))
            .setContentText("$lockedDisplayRatio 成片 · ${lockedTier.spec} · 48k/24bit · 前台服务保活")
            .setSmallIcon(R.drawable.ic_stat_record)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val ACTION_START = "com.xuanyuan.xiaomi15u.START"
        const val ACTION_STOP = "com.xuanyuan.xiaomi15u.STOP"
        /** ACTION_START 携带：录制开始时锁定的 tkhd 旋转角度（0/90/180/270）。 */
        const val EXTRA_ROTATION = "rotation_deg"
        const val CHANNEL_ID = "recording"
        const val NOTIF_ID = 1

        const val STOP_REASON_NONE = 0
        const val STOP_REASON_USB_UNPLUG = 1

        @Volatile var recording = false
            private set
        @Volatile var recordStartMs = 0L
            private set
        @Volatile var lastInfo = ""
            private set
        @Volatile var lastFileUri: Uri? = null
            private set
        @Volatile var lastStopReason = STOP_REASON_NONE
            private set

        /** Activity 设置：预览用 Surface（来自 TextureView）。录制期间保持有效。 */
        @Volatile var previewSurface: Surface? = null

        /**
         * UI 状态回调 (recording, info, stopReason)。Activity 在 onResume 注册、onPause 注销。
         * 与 [recording] 一起构成单一状态源。
         */
        @Volatile var onStateChanged: ((Boolean, String, Int) -> Unit)? = null

        private const val TAG = "xiaomi15u"
    }
}
