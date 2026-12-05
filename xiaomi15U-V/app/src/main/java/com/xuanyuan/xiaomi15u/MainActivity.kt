package com.xuanyuan.xiaomi15u

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.xuanyuan.xiaomi15u.camera.CameraRecorder
import java.io.BufferedOutputStream
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 相机 UI（按 prototype/camera-ui.html v0.4 定案实现，见 spec §14）。
 *
 * 方向方案 A：manifest 声明 configChanges + fullUser，旋转走 onConfigurationChanged()，
 * Activity 与预览 Surface 不重建；录制开始锁当前方向、停止恢复跟随。
 *
 * 状态机：RecordingService.recording + onStateChanged 回调是唯一状态源，
 * 不再靠延时猜测（旧实现会在录制中显示「● 录制」导致连点误开多段，见 spec §13.5.3）。
 */
class MainActivity : Activity() {

    // 取景与叠加层
    private lateinit var textureView: AutoFitTextureView
    private lateinit var overlay: ViewfinderOverlay

    // 顶部
    private lateinit var recDot: TextView
    private lateinit var timeText: TextView
    private lateinit var gridBtn: TextView
    private lateinit var ratioBtn: TextView

    // 底部
    private lateinit var bottomPanel: LinearLayout
    private lateinit var formatBadge: TextView
    private lateinit var deviceText: TextView
    private lateinit var fileEntry: TextView
    private lateinit var statusView: TextView
    private lateinit var shutter: ShutterButton
    private lateinit var toolsLeft: LinearLayout
    private lateinit var toolsRight: LinearLayout
    private lateinit var filebar: LinearLayout
    private lateinit var fileListScroll: ScrollView
    private lateinit var delRow: LinearLayout
    private lateinit var fileTitle: TextView

    // 电平表
    private lateinit var meterL: ProgressBar
    private lateinit var meterR: ProgressBar
    private lateinit var dbL: TextView
    private lateinit var dbR: TextView
    private lateinit var clipL: TextView
    private lateinit var clipR: TextView
    private var peakHoldL = -120f
    private var peakHoldR = -120f
    private var clipTotalL = 0
    private var clipTotalR = 0

    // 文件列表
    private lateinit var fileList: LinearLayout
    private lateinit var fileDialog: FrameLayout
    private lateinit var dialogBox: LinearLayout
    private var selectionMode = false
    private val selected = mutableSetOf<Long>()
    private var filesOpen = false         // 竖屏底部文件列表默认收起（与原型 v0.5 一致）
    private var gridOn = false

    // 相机
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var testRecorder: CameraRecorder? = null   // 「编码器自检」用
    private val uiHandler = Handler(Looper.getMainLooper())
    private var lastToggleMs = 0L                     // 快门防抖

    private val permissions = arrayOf(
        Manifest.permission.CAMERA,
        Manifest.permission.RECORD_AUDIO,
        Manifest.permission.POST_NOTIFICATIONS
    )
    private val requestCode = 1001

    // ---------- 生命周期 ----------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        CaptureProfile.portrait = resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        buildUi()
        textureView.surfaceTextureListener = stl
        scanOrphans()
    }

    override fun onResume() {
        super.onResume()
        // 服务状态回调 = 唯一状态源
        RecordingService.onStateChanged = ::onServiceState
        syncFromService()
        if (!RecordingService.recording && hasPermissions()) openPreview()
        refreshList()
        textureView.post { configureViewfinderTransform() }
    }

    override fun onPause() {
        super.onPause()
        RecordingService.onStateChanged = null
        if (!RecordingService.recording) {
            uiHandler.removeCallbacksAndMessages(null)
            closePreview()
        }
    }

    /** 方向变化：不重建 Activity / 不重建相机会话，只重排 UI、更新取景比例与角标。 */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        CaptureProfile.portrait = newConfig.orientation != Configuration.ORIENTATION_LANDSCAPE
        applyOrientationLayout()
        renderBadges()
        textureView.post { configureViewfinderTransform() }
    }

    private val stl = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
            applyPreviewBufferSize(surface)
            if (hasPermissions()) openPreview() else requestPermissions(permissions, requestCode)
        }
        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
            configureViewfinderTransform()
        }
        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
            // 录制中返回 true：保留 SurfaceTexture，供后台继续录制
            return RecordingService.recording
        }
        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
    }

    private fun applyPreviewBufferSize(surface: SurfaceTexture) {
        val t = CaptureProfile.tier
        surface.setDefaultBufferSize(t.width, t.height)
    }

    private fun hasPermissions() = permissions.all {
        checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == this.requestCode &&
            grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }
        ) {
            openPreview()
            refreshList()
        } else {
            statusView.text = "需要相机/麦克风/通知权限"
        }
    }

    // ---------- 空闲预览 ----------

    private fun openPreview() {
        if (RecordingService.recording) return
        if (captureSession != null || cameraDevice != null) return
        if (!hasPermissions()) return
        val manager = getSystemService(CameraManager::class.java)
        val backId = manager.cameraIdList.firstOrNull { id ->
            manager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: manager.cameraIdList.firstOrNull() ?: return
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        val texture = textureView.surfaceTexture ?: return
        applyPreviewBufferSize(texture)
        val surface = Surface(texture)
        manager.openCamera(backId, object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                cameraDevice = camera
                camera.createCaptureSession(
                    listOf(surface),
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            captureSession = session
                            try {
                                val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                                builder.addTarget(surface)
                                session.setRepeatingRequest(builder.build(), null, null)
                                statusView.text = "预览中 · 点击取景可对焦"
                            } catch (e: Exception) {
                                Log.e(TAG, "preview setRepeating failed", e)
                            }
                        }
                        override fun onConfigureFailed(session: CameraCaptureSession) {}
                    },
                    null
                )
            }
            override fun onDisconnected(camera: CameraDevice) { camera.close() }
            override fun onError(camera: CameraDevice, error: Int) { camera.close() }
        }, null)
        configureViewfinderTransform()
    }

    private fun closePreview() {
        try { captureSession?.close() } catch (_: Exception) {}
        captureSession = null
        try { cameraDevice?.close() } catch (_: Exception) {}
        cameraDevice = null
    }

    /**
     * 预览变换：只做等比缩放填满取景框，**不旋转**。
     *
     * 真机校准（2026-11-28）：Camera2 送进预览 SurfaceTexture 的画面本身已是正立的，
     * 且 `SurfaceTexture.getTransformMatrix()` 为单位阵（HAL 未附加旋转）。
     * 旧实现在竖屏又绕 view 中心 `postRotate(90f)`，把整个竖框内容转成横向，
     * 表现为「画面横躺 + 只占中间一条横带」。8 种变换真机截图对比后确认：
     * 取消旋转即正立且填满；逆时针 90 会往另一边横躺，同样不对。
     *
     * 注意：预览的 SurfaceTexture 与录制的 MediaCodec input Surface 是两条独立 stream，
     * 预览方向不决定成片方向；成片仍由 tkhd display matrix 表达（见 spec §14.5）。
     */
    private fun configureViewfinderTransform() {
        val vw = textureView.width
        val vh = textureView.height
        if (vw <= 0 || vh <= 0) return
        val m = Matrix()
        if (!CaptureProfile.portrait) {
            textureView.setTransform(m)   // 横屏：buffer 与取景框同比例，直接铺满
            return
        }
        val t = CaptureProfile.tier
        val viewRect = RectF(0f, 0f, vw.toFloat(), vh.toFloat())
        // 逻辑尺寸 = (bufferH, bufferW)，与竖屏取景框 (3:4 / 9:16) 同比例 → 等比缩放无拉伸
        val bufferRect = RectF(0f, 0f, t.height.toFloat(), t.width.toFloat())
        val cx = viewRect.centerX(); val cy = viewRect.centerY()
        bufferRect.offset(cx - bufferRect.centerX(), cy - bufferRect.centerY())
        m.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
        textureView.setTransform(m)
    }

    /** 点击取景：显示对焦框 + EV 提示（视觉反馈；真实 AF/EV 联动留待 v2）。 */
    private fun onTapFocus(x: Float, y: Float) {
        overlay.showFocus(x, y)
        statusView.text = "对焦 · EV +0.0"
    }

    // ---------- 录制：状态机 ----------

    private fun toggleRecord() {
        if (testRecorder != null) { statusView.text = "编码器自检中，请稍候"; return }
        // 防抖：350ms 内忽略连点（旧实现会连续 START/STOP 误开多段）
        val now = SystemClock.elapsedRealtime()
        if (now - lastToggleMs < 350) return
        lastToggleMs = now

        val intent = Intent(this, RecordingService::class.java)
        if (!RecordingService.recording) {
            if (!hasPermissions()) { requestPermissions(permissions, requestCode); return }
            closePreview()   // 让服务接管相机会话
            val st = textureView.surfaceTexture
            RecordingService.previewSurface = if (st != null) Surface(st) else null
            peakHoldL = -120f; peakHoldR = -120f
            clipTotalL = 0; clipTotalR = 0

            // 编码帧恒为横向满幅、内容已正立；tkhd 写单位阵，rot 恒 0（spec §14.8 / §14.10）。
            val rot = CaptureProfile.ROTATION_DEG
            intent.action = RecordingService.ACTION_START
            intent.putExtra(RecordingService.EXTRA_ROTATION, rot)
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
            Log.i(TAG, "start: portrait=${CaptureProfile.portrait} -> tkhd rot=$rot")
            startForegroundService(intent)
        } else {
            intent.action = RecordingService.ACTION_STOP
            startService(intent)
        }
        // 不再延时猜测：状态由 RecordingService.onStateChanged 回调推送
    }

    /** 服务状态回调（主线程）：UI 只认这一个源。 */
    private fun onServiceState(recording: Boolean, info: String, reason: Int) {
        renderState(recording, info)
        if (!recording) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER
            openPreview()
            refreshList()
            if (reason == RecordingService.STOP_REASON_USB_UNPLUG) {
                Toast.makeText(this, "USB 麦已拔出 · 已自动停止并保存", Toast.LENGTH_LONG).show()
            }
        }
    }

    /** 从服务静态状态同步一次（onResume / 兜底）。 */
    private fun syncFromService() {
        renderState(RecordingService.recording, RecordingService.lastInfo)
    }

    private fun renderState(recording: Boolean, info: String) {
        shutter.recording = recording
        recDot.visibility = if (recording) View.VISIBLE else View.INVISIBLE
        ratioBtn.isEnabled = !recording       // 录制中锁画幅
        formatBadge.isEnabled = !recording
        if (recording) {
            deviceText.text = currentMicName()
            statusView.text = "录制中"
            if (!uiHandler.hasCallbacks(recTicker)) uiHandler.post(recTicker)
        } else {
            uiHandler.removeCallbacks(recTicker)
            timeText.text = "00:00:00"
            statusView.text = info.ifEmpty { "待机 · 点击取景可对焦" }
        }
        renderBadges()
    }

    private val recTicker = object : Runnable {
        override fun run() {
            if (!RecordingService.recording) { syncFromService(); return }
            val v = NativeBridge.getAudioLevels()
            val pl = v[0]; val pr = v[1]; val rl = v[2]; val rr = v[3]
            clipTotalL += v[4].toInt(); clipTotalR += v[5].toInt()
            peakHoldL = maxOf(pl, peakHoldL - 1.2f)
            peakHoldR = maxOf(pr, peakHoldR - 1.2f)
            updateMeter(meterL, dbL, rl, peakHoldL)
            updateMeter(meterR, dbR, rr, peakHoldR)
            clipL.text = if (clipTotalL > 0) "CLIP ×$clipTotalL" else ""
            clipR.text = if (clipTotalR > 0) "CLIP ×$clipTotalR" else ""
            timeText.text = fmtTime(SystemClock.elapsedRealtime() - RecordingService.recordStartMs)
            uiHandler.postDelayed(this, 80)
        }
    }

    // ---------- 编码器自检（开发工具，原型保留的次要入口） ----------

    private fun startTestEncode() {
        if (testRecorder != null || RecordingService.recording) return
        val texture = textureView.surfaceTexture ?: return
        val previewSurface = Surface(texture)
        closePreview()
        statusView.text = "编码自检中..."
        val resolver = contentResolver
        resolver.delete(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            "${MediaStore.Downloads.DISPLAY_NAME}=?",
            arrayOf("test.h265")
        )
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "test.h265")
            put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/MOV")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
        val out = BufferedOutputStream(resolver.openOutputStream(uri, "rw")!!)
        val rec = CameraRecorder()
        testRecorder = rec
        val t = CaptureProfile.tier
        try {
            rec.open(
                getSystemService(CameraManager::class.java),
                previewSurface,
                t.width, t.height, t.bitrate,
                onConfig = { cfg ->
                    val sc = byteArrayOf(0, 0, 0, 1)
                    out.write(sc); out.write(cfg.vps)
                    out.write(sc); out.write(cfg.sps)
                    out.write(sc); out.write(cfg.pps)
                },
                onFrame = { data, _, _ -> out.write(data) }
            )
        } catch (e: Exception) {
            Log.e(TAG, "CameraRecorder.open failed", e)
            out.close(); resolver.delete(uri, null, null)
            testRecorder = null
            statusView.text = "打开失败: ${e.message}"
            openPreview(); return
        }
        uiHandler.postDelayed({
            rec.close(); out.flush(); out.close()
            values.clear(); values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            statusView.text = "自检完成: ${rec.frameCount} 帧 / ${rec.keyFrameCount} 关键帧"
            testRecorder = null
            openPreview()
        }, 5000)
    }

    // ---------- 档位 / 角标 / 电平 ----------

    private fun toggleTier() {
        if (RecordingService.recording) {
            Toast.makeText(this, "录制中锁定画幅，停止后再切换", Toast.LENGTH_SHORT).show()
            return
        }
        val t = CaptureProfile.toggleTier()
        Toast.makeText(this, if (t == CaptureProfile.Tier.FULL) "切到 4:3 满幅（零裁切）" else "切到 16:9 裁切", Toast.LENGTH_SHORT).show()
        // 尺寸变化需重建预览会话与 buffer
        closePreview()
        textureView.surfaceTexture?.let { applyPreviewBufferSize(it) }
        applyViewfinderRatio()
        openPreview()
        renderBadges()
        textureView.post { configureViewfinderTransform() }
    }

    private fun applyViewfinderRatio() {
        val (w, h) = CaptureProfile.viewfinderRatio
        textureView.setAspectRatio(w, h)
        overlay.setAspectRatio(w, h)
        overlay.portrait = CaptureProfile.portrait
        overlay.crop = CaptureProfile.tier == CaptureProfile.Tier.CROP
        overlay.invalidate()
    }

    private fun renderBadges() {
        val info = RecordingService.lastInfo
        val mic = if (currentMicName() == "内置麦克风") "内置麦" else "USB麦"
        formatBadge.text = if (info.startsWith("OK"))
            CaptureProfile.badge(info, mic)
        else "成片${CaptureProfile.displayRatio} · ${CaptureProfile.tier.spec}"
        deviceText.text = currentMicName()
        ratioBtn.text = CaptureProfile.displayRatio
        gridBtn.isSelected = gridOn
        overlay.portrait = CaptureProfile.portrait
        overlay.crop = CaptureProfile.tier == CaptureProfile.Tier.CROP
        overlay.invalidate()
        fileTitle.text = "录像文件"
    }

    private fun updateMeter(bar: ProgressBar, dbView: TextView, rms: Float, peak: Float) {
        val rmsPct = ((rms + 60f) / 60f * 100).coerceIn(0f, 100f)
        val peakPct = ((peak + 60f) / 60f * 100).coerceIn(0f, 100f)
        bar.progress = rmsPct.toInt()
        bar.secondaryProgress = peakPct.toInt()
        dbView.text = if (rms <= -119f) "  -" else "%+.1f".format(peak)
        dbView.setTextColor(
            if (peak >= -1f) Color.parseColor("#FF5252")
            else if (peak >= -6f) Color.parseColor("#FFC107")
            else Color.LTGRAY
        )
    }

    private fun currentMicName(): String {
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        val devs = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val usb = devs.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_DEVICE }
        return usb?.productName?.toString() ?: "内置麦克风"
    }

    // ---------- 文件列表 ----------

    /**
     * 查询 Download/MOV 下已发布的录像。
     * 修复（spec §13.5.3 问题 2）：旧版只在停止录制后调用且按 RELATIVE_PATH 过滤，
     * 进入界面时从不刷新，导致显示初始的「录像文件（暂无）」。
     * 现在 onCreate/onResume/停止后都刷新，只按 DISPLAY_NAME + IS_PENDING=0 过滤，
     * 避免路径格式差异；单文件 uri 用 ContentUris.withAppendedId 构造。
     */
    private fun refreshList() {
        fileList.removeAllViews()
        val dp = { v: Int -> (resources.displayMetrics.density * v).toInt() }
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val where = "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? AND " +
                "${MediaStore.Downloads.IS_PENDING} = 0"
        val cursor = try {
            contentResolver.query(
                collection, null, where, arrayOf("V_%.mov"),
                "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
            )
        } catch (e: Exception) {
            Log.w(TAG, "refreshList query failed: ${e.message}")
            null
        }
        if (cursor == null) { fileEntry.text = "文件（0）"; return }
        var count = 0
        cursor.use { c ->
            val idCol = c.getColumnIndex(MediaStore.MediaColumns._ID)
            val nameCol = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
            val sizeCol = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
            val dateCol = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
            while (c.moveToNext()) {
                val id = if (idCol >= 0) c.getLong(idCol) else -1L
                if (id < 0) continue
                val uri = ContentUris.withAppendedId(collection, id)
                val name = if (nameCol >= 0) c.getString(nameCol) ?: continue else continue
                val size = if (sizeCol >= 0) c.getLong(sizeCol) else 0L
                val date = if (dateCol >= 0) c.getLong(dateCol) else 0L
                fileList.addView(makeFileRow(id, uri, name, size, date, dp))
                count++
            }
        }
        fileEntry.text = "文件（$count）"
        fileTitle.text = "录像文件（$count）"
    }

    private fun makeFileRow(
        id: Long, uri: android.net.Uri, name: String, size: Long, date: Long,
        dp: (Int) -> Int
    ): LinearLayout {
        val isSelected = selected.contains(id)
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = roundedBg(if (selectionMode && isSelected) "#2E2E38" else "#1A1A20", dp(8))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                .also { it.topMargin = dp(6) }
            setOnClickListener {
                if (selectionMode) {
                    if (selected.contains(id)) selected.remove(id) else selected.add(id)
                    refreshList()
                } else {
                    startActivity(Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "video/quicktime")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    })
                }
            }
            setOnLongClickListener { selectionMode = true; selected.add(id); refreshList(); true }
            addView(TextView(this@MainActivity).apply {
                text = if (selectionMode) (if (isSelected) "✓ " else "○ ") else "▶  "
                setTextColor(if (isSelected) Color.parseColor("#7CFFB2") else Color.GRAY)
                textSize = 15f; typeface = Typeface.DEFAULT_BOLD
            })
            addView(TextView(this@MainActivity).apply {
                text = name
                setTextColor(Color.WHITE); textSize = 14f
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            })
            addView(TextView(this@MainActivity).apply {
                text = "%.1fMB · %s".format(
                    size / 1048576.0,
                    SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(date * 1000))
                )
                setTextColor(Color.GRAY); textSize = 12f
            })
        }
    }

    private fun toggleSelection() {
        selectionMode = !selectionMode
        if (!selectionMode) selected.clear()
        delRow.visibility = if (selectionMode) View.VISIBLE else View.GONE
        refreshList()
    }

    private fun deleteSelected() {
        var n = 0
        for (id in selected.toList()) {
            try {
                contentResolver.delete(ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id), null, null)
                n++
            } catch (e: Exception) { Log.w(TAG, "delete failed id=$id: ${e.message}") }
        }
        selected.clear(); selectionMode = false
        delRow.visibility = View.GONE
        refreshList()
        statusView.text = "已删除 $n 个文件"
    }

    /** 「文件（N）」入口：弹出可播放的文件列表弹层。 */
    private fun showFileDialog() {
        dialogBox.removeAllViews()
        val dp = { v: Int -> (resources.displayMetrics.density * v).toInt() }
        dialogBox.addView(TextView(this).apply {
            text = "${fileEntry.text} · 点击播放"; setTextColor(Color.WHITE)
            textSize = 14f; typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(8))
        })
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val cursor = try {
            contentResolver.query(
                collection, null,
                "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? AND ${MediaStore.Downloads.IS_PENDING} = 0",
                arrayOf("V_%.mov"), "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
            )
        } catch (_: Exception) { null }
        var count = 0
        cursor?.use { c ->
            val idCol = c.getColumnIndex(MediaStore.MediaColumns._ID)
            val nameCol = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
            while (c.moveToNext()) {
                val id = if (idCol >= 0) c.getLong(idCol) else -1
                val name = if (nameCol >= 0) c.getString(nameCol) ?: continue else continue
                if (id < 0) continue
                dialogBox.addView(TextView(this).apply {
                    text = "▶  $name"
                    setTextColor(Color.parseColor("#DDE0E2")); textSize = 12f
                    setPadding(0, dp(9), 0, dp(9))
                    setOnClickListener {
                        hideFileDialog()
                        startActivity(Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(ContentUris.withAppendedId(collection, id), "video/quicktime")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        })
                    }
                })
                count++
            }
        }
        if (count == 0) dialogBox.addView(TextView(this).apply {
            text = "（暂无）"; setTextColor(Color.GRAY); textSize = 12f
            setPadding(0, dp(10), 0, dp(6))
        })
        dialogBox.addView(Button(this).apply {
            text = "关闭"; textSize = 12f
            setOnClickListener { hideFileDialog() }
        })
        fileDialog.visibility = View.VISIBLE
    }

    private fun hideFileDialog() { fileDialog.visibility = View.GONE }

    /** 启动时扫描孤儿 MOV（moov 未写，多半是上次强杀）→ 改名加 _broken 提示，原始数据不丢。 */
    private fun scanOrphans() {
        try {
            val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val cursor = contentResolver.query(
                collection, null,
                "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
                arrayOf("V_%.mov"), null
            ) ?: return
            var broken = 0
            cursor.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                while (c.moveToNext()) {
                    val id = c.getLong(idCol)
                    val name = c.getString(nameCol) ?: continue
                    if (name.contains("_broken")) continue
                    val uri = ContentUris.withAppendedId(collection, id)
                    val hasMoov = try {
                        contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                            val size = pfd.statSize
                            if (size < 48) return@use false
                            val fis = FileInputStream(pfd.fileDescriptor)
                            val hdr = ByteArray(8)
                            fis.channel.position(32)
                            if (fis.read(hdr) != 8) return@use false
                            val mdatSize = readU64Be(hdr, 0)
                            val moovOff = 24L + mdatSize
                            if (moovOff + 8 > size) return@use false
                            val type = ByteArray(4)
                            fis.channel.position(moovOff + 4)
                            if (fis.read(type) != 4) return@use false
                            type[0] == 'm'.code.toByte() && type[1] == 'o'.code.toByte() &&
                                type[2] == 'o'.code.toByte() && type[3] == 'v'.code.toByte()
                        } ?: false
                    } catch (_: Exception) { true }
                    if (!hasMoov) {
                        val v = ContentValues().apply {
                            put(MediaStore.Downloads.DISPLAY_NAME, name.removeSuffix(".mov") + "_broken.mov")
                        }
                        contentResolver.update(uri, v, null, null)
                        broken++
                    }
                }
            }
            if (broken > 0) statusView.text = "发现 $broken 个未正常关闭的文件（已标 _broken，数据保留）"
        } catch (e: Exception) {
            Log.w(TAG, "scanOrphans failed: ${e.message}")
        }
    }

    private fun readU64Be(b: ByteArray, off: Int): Long {
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (b[off + i].toLong() and 0xff)
        return v
    }

    // ---------- UI 构建 ----------

    private fun buildUi() {
        val dp = { v: Int -> (resources.displayMetrics.density * v).toInt() }
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        // 取景框 + 叠加层：同比例测量、同贴顶部栏下沿对齐（「网格 / 比例」那一行的下方），
        // 不再居中，避免画面浮在屏幕中间。用户 2026-11-28 要求预览框靠上。
        val (rw, rh) = CaptureProfile.viewfinderRatio
        val topBarH = dp(48)
        // 两者必须用完全一致的 LayoutParams，网格 / 裁切遮罩才能精确盖在画面上。
        fun viewfinderParams() = FrameLayout.LayoutParams(
            MATCH_PARENT, MATCH_PARENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).also { it.topMargin = topBarH }
        textureView = AutoFitTextureView(this).apply { setAspectRatio(rw, rh) }
        textureView.setOnTouchListener { v, e ->
            if (e.action == android.view.MotionEvent.ACTION_UP) {
                v.performClick()
                onTapFocus(e.x, e.y)
            }
            true
        }
        root.addView(textureView, viewfinderParams())

        overlay = ViewfinderOverlay(this).apply {
            setAspectRatio(rw, rh)
            portrait = CaptureProfile.portrait
            crop = CaptureProfile.tier == CaptureProfile.Tier.CROP
        }
        root.addView(overlay, viewfinderParams())

        // 顶部：REC + 计时 + 网格 + 画幅。固定 48dp 高度，取景框以它为基准下移。
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), 0)
            setBackgroundColor(0x66000000)
        }
        recDot = TextView(this).apply {
            text = "● REC"; setTextColor(Color.parseColor("#FF5252"))
            textSize = 13f; typeface = Typeface.DEFAULT_BOLD; visibility = View.INVISIBLE
        }
        timeText = TextView(this).apply {
            text = "00:00:00"; setTextColor(Color.WHITE); textSize = 17f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).also { it.marginStart = dp(10) }
        }
        gridBtn = TextView(this).apply {
            text = "网格"; setTextColor(Color.parseColor("#E8EAEC")); textSize = 11f
            gravity = Gravity.CENTER
            background = roundedBg("#33FFFFFF", dp(8))
            setPadding(dp(9), dp(6), dp(9), dp(6))
            setOnClickListener {
                gridOn = !gridOn
                this@MainActivity.overlay.gridOn = gridOn
                this@MainActivity.overlay.invalidate()
                gridBtn.text = if (gridOn) "网格✓" else "网格"
            }
        }
        ratioBtn = TextView(this).apply {
            text = CaptureProfile.displayRatio; setTextColor(Color.parseColor("#E8EAEC")); textSize = 11f
            gravity = Gravity.CENTER
            background = roundedBg("#33FFFFFF", dp(8))
            setPadding(dp(9), dp(6), dp(9), dp(6))
            setOnClickListener { toggleTier() }
        }
        topBar.addView(recDot); topBar.addView(timeText)
        topBar.addView(gridBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).also { it.marginEnd = dp(8) })
        topBar.addView(ratioBtn)
        root.addView(topBar, FrameLayout.LayoutParams(MATCH_PARENT, topBarH, Gravity.TOP))

        // 底部面板
        bottomPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
            setBackgroundColor(0xE6101214.toInt())
        }
        val badgeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        formatBadge = TextView(this).apply {
            text = "成片${CaptureProfile.displayRatio} · ${CaptureProfile.tier.spec}"
            setTextColor(Color.parseColor("#7CFFB2")); textSize = 11f
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = roundedBg("#1D2B22", dp(6))
            setOnClickListener { toggleTier() }
        }
        deviceText = TextView(this).apply {
            text = "内置麦克风"; textSize = 10.5f; setTextColor(Color.GRAY)
            setPadding(dp(8), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        fileEntry = TextView(this).apply {
            text = "文件（0）"; textSize = 10.5f; setTextColor(Color.parseColor("#C7CBD0"))
            setPadding(dp(8), dp(5), dp(8), dp(5))
            background = roundedBg("#22FFFFFF", dp(6))
            setOnClickListener { showFileDialog() }
        }
        badgeRow.addView(formatBadge); badgeRow.addView(deviceText); badgeRow.addView(fileEntry)
        bottomPanel.addView(badgeRow)

        fun meterRow(tag: String): LinearLayout {
            val label = TextView(this).apply { text = tag; setTextColor(Color.GRAY); textSize = 12f }
            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100; progress = 0
                progressDrawable = roundedBg("#26262E", dp(4))
                layoutParams = LinearLayout.LayoutParams(0, dp(7), 1f)
            }
            val db = TextView(this).apply {
                text = "  -"; setTextColor(Color.LTGRAY); textSize = 11f
                minWidth = dp(52); gravity = Gravity.END
            }
            val clip = TextView(this).apply {
                text = ""; setTextColor(Color.parseColor("#FF5252")); textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
            }
            return LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(3), 0, 0)
                addView(label); addView(spacer(dp(8), 1)); addView(bar); addView(db); addView(clip)
            }.also { row ->
                if (tag == "L") { meterL = bar; dbL = db; clipL = clip }
                else { meterR = bar; dbR = db; clipR = clip }
            }
        }
        bottomPanel.addView(meterRow("L"))
        bottomPanel.addView(meterRow("R"))

        statusView = TextView(this).apply {
            text = "待机 · 点击取景可对焦"; setTextColor(Color.WHITE); textSize = 11f
            setPadding(0, dp(6), 0, dp(4))
        }
        bottomPanel.addView(statusView)

        // 控制行：工具 | 圆形快门 | 工具
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        shutter = ShutterButton(this).apply {
            setOnClickListener { toggleRecord() }
        }
        toolsLeft = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            addView(TextView(this@MainActivity).apply {
                text = "管理文件"; textSize = 10.5f
                setTextColor(Color.parseColor("#C7CBD0")); gravity = Gravity.CENTER
                setPadding(dp(4), dp(6), dp(4), dp(6))
                background = roundedBg("#22FFFFFF", dp(7))
                setOnClickListener { toggleSelection() }
            })
        }
        toolsRight = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            addView(TextView(this@MainActivity).apply {
                text = "编码器自检"; textSize = 10.5f
                setTextColor(Color.parseColor("#C7CBD0")); gravity = Gravity.CENTER
                setPadding(dp(4), dp(5), dp(4), dp(5))
                background = roundedBg("#22FFFFFF", dp(7))
                setOnClickListener { startTestEncode() }
            })
            addView(TextView(this@MainActivity).apply {
                text = "展开文件"; textSize = 10.5f
                setTextColor(Color.parseColor("#C7CBD0")); gravity = Gravity.CENTER
                setPadding(dp(4), dp(5), dp(4), dp(5))
                background = roundedBg("#22FFFFFF", dp(7))
                setOnClickListener {
                    filesOpen = !filesOpen
                    fileListScroll.visibility = if (filesOpen) View.VISIBLE else View.GONE
                    (this as TextView).text = if (filesOpen) "收起文件" else "展开文件"
                }
            })
        }
        controls.addView(toolsLeft)
        controls.addView(shutter, LinearLayout.LayoutParams(dp(70), dp(70)).also {
            it.marginStart = dp(10); it.marginEnd = dp(10)
        })
        controls.addView(toolsRight)
        bottomPanel.addView(controls)

        // 文件列表（可折叠）
        filebar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(2))
        }
        fileTitle = TextView(this).apply {
            text = "录像文件"; setTextColor(Color.GRAY); textSize = 11f
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        filebar.addView(fileTitle)
        filebar.addView(TextView(this).apply {
            text = "Download/MOV"; setTextColor(Color.GRAY); textSize = 10f
        })
        bottomPanel.addView(filebar)

        delRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END
            visibility = View.GONE
        }
        delRow.addView(TextView(this).apply {
            text = "删除所选"; setTextColor(Color.parseColor("#FF8A8E")); textSize = 12f
            typeface = Typeface.DEFAULT_BOLD; setPadding(dp(12), dp(4), dp(12), dp(4))
            setOnClickListener { deleteSelected() }
        })
        bottomPanel.addView(delRow)

        fileList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fileListScroll = ScrollView(this).apply {
            addView(fileList)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(160))
        }
        bottomPanel.addView(fileListScroll)

        root.addView(bottomPanel, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))

        // 文件弹层
        fileDialog = FrameLayout(this).apply {
            setBackgroundColor(0x8A000000.toInt())
            visibility = View.GONE
            setOnClickListener { hideFileDialog() }
        }
        dialogBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            background = roundedBg("#1B1E21", dp(14))
        }
        val dlgParams = FrameLayout.LayoutParams(dp(300), WRAP_CONTENT, Gravity.CENTER)
        fileDialog.addView(dialogBox, dlgParams)
        root.addView(fileDialog, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        setContentView(root)
        applyOrientationLayout()
    }

    /** 横屏紧凑布局：隐藏文件区与工具列，压缩 padding（原型 v0.4）。 */
    private fun applyOrientationLayout() {
        val landscape = !CaptureProfile.portrait
        val dp = { v: Int -> (resources.displayMetrics.density * v).toInt() }
        bottomPanel.setPadding(dp(16), if (landscape) dp(8) else dp(12), dp(16), if (landscape) dp(10) else dp(16))
        val gone = if (landscape) View.GONE else View.VISIBLE
        filebar.visibility = gone
        fileListScroll.visibility = if (landscape) View.GONE else if (filesOpen) View.VISIBLE else View.GONE
        delRow.visibility = if (landscape) View.GONE else if (selectionMode) View.VISIBLE else View.GONE
        toolsLeft.visibility = gone
        toolsRight.visibility = gone
        applyViewfinderRatio()
    }

    private fun spacer(w: Int, h: Int) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(w, h)
    }

    private fun roundedBg(color: String, radius: Int) =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(Color.parseColor(color)); cornerRadius = radius.toFloat()
        }

    private fun fmtTime(ms: Long): String {
        val s = ms / 1000
        return "%02d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60)
    }

    companion object {
        private const val TAG = "xiaomi15u"
        private const val MATCH_PARENT = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP_CONTENT = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}

/** 按宽高比测量的 TextureView：取景框比例随方向/档位变化（3:4 / 4:3 / 9:16 / 16:9）。 */
private class AutoFitTextureView(context: android.content.Context) : TextureView(context) {
    private var ratioWidth = 0
    private var ratioHeight = 0
    fun setAspectRatio(width: Int, height: Int) {
        require(width > 0 && height > 0)
        ratioWidth = width; ratioHeight = height
        requestLayout()
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = View.MeasureSpec.getSize(widthMeasureSpec)
        val height = View.MeasureSpec.getSize(heightMeasureSpec)
        if (ratioWidth == 0 || ratioHeight == 0) {
            setMeasuredDimension(width, height)
        } else {
            if (width.toLong() * ratioHeight < height.toLong() * ratioWidth) {
                setMeasuredDimension(width, width * ratioHeight / ratioWidth)
            } else {
                setMeasuredDimension(height * ratioWidth / ratioHeight, height)
            }
        }
    }
}

/** 圆形快门：待机为红色圆芯，录制中缩成小方块。 */
private class ShutterButton(context: android.content.Context) : View(context) {
    var recording = false
        set(v) { field = v; invalidate() }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.argb(217, 255, 255, 255)
        strokeWidth = 6f
    }
    private val core = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E5484D"); style = Paint.Style.FILL
    }
    init { isClickable = true }
    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val cx = width / 2f; val cy = height / 2f
        val r = minOf(width, height) / 2f - 6f
        c.drawCircle(cx, cy, r, ring)
        if (recording) {
            val s = r * 0.42f
            c.drawRoundRect(RectF(cx - s, cy - s, cx + s, cy + s), 6f, 6f, core)
        } else {
            c.drawCircle(cx, cy, r * 0.78f, core)
        }
    }
}

/** 取景叠加层：三分网格、16:9 裁切遮罩、成片角标、点击对焦框。 */
private class ViewfinderOverlay(context: android.content.Context) : View(context) {
    var gridOn = false
    var portrait = true
    var crop = false
    private var ratioWidth = 0
    private var ratioHeight = 0
    private var focusX = -1f
    private var focusY = -1f
    private var focusStamp = 0L

    /** 与取景框相同的比例测量，保证叠加层与 TextureView 精确对齐。 */
    fun setAspectRatio(width: Int, height: Int) {
        require(width > 0 && height > 0)
        ratioWidth = width; ratioHeight = height
        requestLayout()
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = View.MeasureSpec.getSize(widthMeasureSpec)
        val height = View.MeasureSpec.getSize(heightMeasureSpec)
        if (ratioWidth == 0 || ratioHeight == 0) {
            setMeasuredDimension(width, height)
        } else if (width.toLong() * ratioHeight < height.toLong() * ratioWidth) {
            setMeasuredDimension(width, width * ratioHeight / ratioWidth)
        } else {
            setMeasuredDimension(height * ratioWidth / ratioHeight, height)
        }
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#42FFFFFF"); strokeWidth = 1f
    }
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#AD060809"); style = Paint.Style.FILL
    }
    private val focusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E8B341"); style = Paint.Style.STROKE; strokeWidth = 2f
    }
    private val tagBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#85000000"); style = Paint.Style.FILL
    }
    private val tagText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EFF1F2"); textSize = 26f; typeface = Typeface.MONOSPACE
    }
    private val smallText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#BFFFFFFF"); textSize = 22f
    }
    fun showFocus(x: Float, y: Float) {
        focusX = x; focusY = y; focusStamp = SystemClock.elapsedRealtime(); invalidate()
    }
    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val w = width.toFloat(); val h = height.toFloat()
        // 成片角标
        val tag = when {
            crop && portrait -> "9:16 · 左右各裁 12.5%"
            crop -> "16:9 · 上下各裁 12.5%"
            portrait -> "3:4 FULL SENSOR · 零裁切"
            else -> "4:3 FULL SENSOR · 零裁切"
        }
        c.drawRoundRect(RectF(16f, 16f, 16f + tagText.measureText(tag) + 24f, 58f), 8f, 8f, tagBg)
        c.drawText(tag, 28f, 44f, tagText)
        // 16:9 裁切遮罩：竖握左右竖条，横握上下横条
        if (crop) {
            if (portrait) {
                val bw = w * 0.125f
                c.drawRect(0f, 0f, bw, h, maskPaint)
                c.drawRect(w - bw, 0f, w, h, maskPaint)
            } else {
                val bh = h * 0.125f
                c.drawRect(0f, 0f, w, bh, maskPaint)
                c.drawRect(0f, h - bh, w, h, maskPaint)
            }
            c.drawText("裁掉 12.5%", w - 150f, h / 2f, smallText)
        }
        // 三分网格
        if (gridOn) {
            c.drawLine(w / 3f, 0f, w / 3f, h, gridPaint)
            c.drawLine(2f * w / 3f, 0f, 2f * w / 3f, h, gridPaint)
            c.drawLine(0f, h / 3f, w, h / 3f, gridPaint)
            c.drawLine(0f, 2f * h / 3f, w, 2f * h / 3f, gridPaint)
        }
        // 对焦框（1.2s 内显示）
        if (focusStamp > 0 && SystemClock.elapsedRealtime() - focusStamp < 1200) {
            val s = 76f
            c.drawRoundRect(RectF(focusX - s / 2, focusY - s / 2, focusX + s / 2, focusY + s / 2), 6f, 6f, focusPaint)
            c.drawCircle(focusX, focusY, 4f, focusPaint)
            postInvalidateDelayed(80)
        }
    }
}
