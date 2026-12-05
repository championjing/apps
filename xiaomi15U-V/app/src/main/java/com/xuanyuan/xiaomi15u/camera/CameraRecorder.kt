package com.xuanyuan.xiaomi15u.camera

import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Range
import android.view.Surface
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Camera2 + MediaCodec HEVC 硬编，尺寸/码率由档位参数决定（见 CaptureProfile.Tier）。
 * 输出为 Annex-B H.265：先到 csd(VPS/SPS/PPS)，再逐帧。
 * 编码帧恒为横向（宽 > 高），与握持方向无关；视频轨 `tkhd` 写单位阵（不旋转）。
 * 尺寸必须取自 `availableStreamConfigurations` 列表内的横版尺寸：真机已验证
 * 1200×1600 竖版 IMPLEMENTATION_DEFINED 流会被 HAL 的 CheckValidStreamConfig() 拒绝。
 */
class CameraRecorder {

    data class Config(val vps: ByteArray, val sps: ByteArray, val pps: ByteArray)

    private var cameraDevice: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null

    private val cameraThread = HandlerThread("CameraThread").apply { start() }
    private val cameraHandler = Handler(cameraThread.looper)
    private var outputThread: Thread? = null
    private val running = AtomicBoolean(false)

    @Volatile private var pendingVps: ByteArray? = null
    @Volatile private var pendingSps: ByteArray? = null
    @Volatile private var pendingPps: ByteArray? = null

    var frameCount = 0
        private set
    var keyFrameCount = 0
        private set

    /**
     * 打开相机 + 编码器并开始出帧。onConfig 在拿到完整 VPS/SPS/PPS 时回调一次。
     * width/height/bitrate 来自 CaptureProfile.Tier（FULL 1600×1200/18.5M 或 CROP 1920×1080/20M），
     * 均已在真机 media_codecs.xml / availableStreamConfigurations 探测确认支持。
     */
    fun open(
        manager: CameraManager,
        previewSurface: Surface,
        width: Int,
        height: Int,
        bitrate: Int,
        onConfig: (Config) -> Unit,
        onFrame: (ByteArray, Long, Boolean) -> Unit
    ) {
        if (running.get()) return
        val backId = manager.cameraIdList.firstOrNull { id ->
            manager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: manager.cameraIdList.firstOrNull()
        ?: throw IllegalStateException("no camera")

        // 选 HEVC 硬编
        val codecName = findHevcHwEncoder()
        Log.i(TAG, "using encoder: $codecName, size=${width}x${height}, bitrate=$bitrate")
        val mediaCodec = MediaCodec.createByCodecName(codecName)
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, width, height).apply {
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1) // 1 秒一个 I 帧
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        }
        mediaCodec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val encodeSurface = mediaCodec.createInputSurface()
        mediaCodec.start()
        this.codec = mediaCodec
        this.inputSurface = encodeSurface

        // 输出线程
        running.set(true)
        frameCount = 0
        keyFrameCount = 0
        pendingVps = null; pendingSps = null; pendingPps = null
        outputThread = Thread({ outputLoop(mediaCodec, onConfig, onFrame) }, "HevcOut").apply { start() }

        // 打开相机 + 会话（预览 + 编码两个 target）。权限由 Activity 层保证。
        manager.openCamera(backId, object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                cameraDevice = camera
                camera.createCaptureSession(
                    listOf(previewSurface, encodeSurface),
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(s: CameraCaptureSession) {
                            session = s
                            try {
                                val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
                                builder.addTarget(previewSurface)
                                builder.addTarget(encodeSurface)
                                builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(30, 30))
                                builder.set(CaptureRequest.CONTROL_AF_MODE,
                                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                                // API 37 无 SCENE_MODE key，用 CONTROL_SCENE_MODE；关场景模式值为 DISABLED（非 OFF）
                                builder.set(CaptureRequest.CONTROL_SCENE_MODE,
                                    CaptureRequest.CONTROL_SCENE_MODE_DISABLED)
                                builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
                                builder.set(CaptureRequest.NOISE_REDUCTION_MODE,
                                    CaptureRequest.NOISE_REDUCTION_MODE_OFF)
                                builder.set(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE,
                                    CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_OFF)
                                s.setRepeatingRequest(builder.build(), null, cameraHandler)
                                Log.i(TAG, "capture session configured, repeating")
                            } catch (e: Exception) {
                                Log.e(TAG, "setRepeatingRequest failed", e)
                            }
                        }
                        override fun onConfigureFailed(s: CameraCaptureSession) {
                            Log.e(TAG, "capture session configure failed")
                        }
                    },
                    cameraHandler
                )
            }
            override fun onDisconnected(camera: CameraDevice) { camera.close() }
            override fun onError(camera: CameraDevice, error: Int) {
                Log.e(TAG, "camera error $error")
                camera.close()
            }
        }, cameraHandler)
    }

    private fun outputLoop(
        mediaCodec: MediaCodec,
        onConfig: (Config) -> Unit,
        onFrame: (ByteArray, Long, Boolean) -> Unit
    ) {
        val info = MediaCodec.BufferInfo()
        var configSent = false
        while (running.get()) {
            val idx = mediaCodec.dequeueOutputBuffer(info, 10_000)
            when {
                idx >= 0 -> {
                    val buf = mediaCodec.getOutputBuffer(idx)
                    if (buf != null && info.size > 0) {
                        val data = ByteArray(info.size)
                        buf.position(info.offset)
                        buf.get(data, 0, info.size)
                        val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        val isKey = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                        if (isConfig) {
                            ingestCsd(data)
                        }
                        if (!configSent) {
                            val v = pendingVps; val p = pendingSps; val s = pendingPps
                            if (v != null && p != null && s != null) {
                                configSent = true
                                Log.i(TAG, "got csd: vps=${v.size} sps=${p.size} pps=${s.size}")
                                onConfig(Config(v, p, s))
                            }
                        }
                        // 仅非配置帧回调为"视频帧"（csd 已由 onConfig 单独交给 muxer 写 hvcC）。
                        // 否则首帧可能是 VPS/SPS/PPS，其 PTS 会被误当作视频 t=0 锚点。
                        if (!isConfig) {
                            onFrame(data, info.presentationTimeUs, isKey)
                            if (isKey) keyFrameCount++
                            frameCount++
                        }
                    }
                    mediaCodec.releaseOutputBuffer(idx, false)
                }
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    Log.i(TAG, "output format changed: ${mediaCodec.outputFormat}")
                }
                // INFO_TRY_AGAIN_LATER -> loop
            }
        }
        // drain 剩余
        while (true) {
            val idx = mediaCodec.dequeueOutputBuffer(info, 0)
            if (idx < 0) break
            val buf = mediaCodec.getOutputBuffer(idx)
            if (buf != null && info.size > 0) {
                val data = ByteArray(info.size)
                buf.position(info.offset); buf.get(data, 0, info.size)
                onFrame(data, info.presentationTimeUs,
                    (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0)
            }
            mediaCodec.releaseOutputBuffer(idx, false)
        }
    }

    /** Annex-B csd 里可能一个 buffer 含 VPS+SPS+PPS，按起始码切分按 type 归类。 */
    private fun ingestCsd(data: ByteArray) {
        val nals = splitAnnexB(data)
        for (nal in nals) {
            if (nal.isEmpty()) continue
            val type = (nal[0].toInt() shr 1) and 0x3f // HEVC NAL type 高 6 bit
            when (type) {
                32 -> pendingVps = nal
                33 -> pendingSps = nal
                34 -> pendingPps = nal
            }
        }
    }

    private fun splitAnnexB(data: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        var i = 0
        val n = data.size
        while (i < n) {
            // 找起始码 00 00 01 或 00 00 00 01
            var sc = -1
            var scLen = 0
            for (j in i until n - 2) {
                if (data[j] == 0.toByte() && data[j + 1] == 0.toByte()) {
                    if (j + 2 < n && data[j + 2] == 1.toByte()) { sc = j; scLen = 3; break }
                    if (j + 3 < n && data[j + 3] == 1.toByte()) { sc = j; scLen = 4; break }
                }
            }
            if (sc < 0) { out.add(data.copyOfRange(i, n)); break }
            if (sc > i) out.add(data.copyOfRange(i, sc))
            val next = findNextStartCode(data, sc + scLen)
            val end = if (next < 0) n else next
            out.add(data.copyOfRange(sc + scLen, end))
            i = end
        }
        return out
    }

    private fun findNextStartCode(data: ByteArray, from: Int): Int {
        for (j in from until data.size - 2) {
            if (data[j] == 0.toByte() && data[j + 1] == 0.toByte() &&
                (data[j + 2] == 1.toByte() || (j + 3 < data.size && data[j + 2] == 0.toByte() && data[j + 3] == 1.toByte()))
            ) return j
        }
        return -1
    }

    fun close() {
        running.set(false)
        try { outputThread?.join(2000) } catch (_: InterruptedException) {}
        outputThread = null
        try { session?.abortCaptures() } catch (_: Exception) {}
        try { session?.close() } catch (_: Exception) {}
        session = null
        try { cameraDevice?.close() } catch (_: Exception) {}
        cameraDevice = null
        try { codec?.stop() } catch (_: Exception) {}
        try { codec?.release() } catch (_: Exception) {}
        codec = null
        inputSurface = null
    }

    private fun findHevcHwEncoder(): String {
        val list = MediaCodecList(MediaCodecList.ALL_CODECS)
        val info = list.codecInfos.firstOrNull {
            it.isEncoder && it.isHardwareAccelerated &&
                it.supportedTypes.contains(MediaFormat.MIMETYPE_VIDEO_HEVC)
        }
        return info?.name ?: MediaFormat.MIMETYPE_VIDEO_HEVC
    }

    companion object {
        private const val TAG = "xiaomi15u"
    }
}
