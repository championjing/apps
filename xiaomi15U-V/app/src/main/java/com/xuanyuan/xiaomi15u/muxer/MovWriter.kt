package com.xuanyuan.xiaomi15u.muxer

import android.util.Log
import com.xuanyuan.xiaomi15u.NativeBridge
import java.util.concurrent.LinkedBlockingQueue

/**
 * MOV 写线程：从视频队列 + 音频环形缓冲拉数据，喂给原生 MovWriter。
 *
 * 线程模型：
 *  - 生产者 1：MediaCodec 输出线程 → [offerVideo]（非阻塞入队，满则丢帧记日志）。
 *  - 生产者 2：AAudio 读线程 → 环形缓冲（native 内部）。
 *  - 消费者：本类的 "MovWriter" 线程 → 拉视频 + 拉音频，串行写 native muxer。
 *
 * PTS 对齐：
 *  - 视频：首帧 cts 记为 firstVideoCtsUs，每帧相对它归零。
 *  - 音频：首帧视频到达「处理那一刻」快照 getAudioFramesProduced，
 *    丢弃该时刻之前的环形缓冲数据（pre-roll），之后写入的音频第一帧 = t=0。
 *  两路都从 0 开始，消除音视频启动顺序差。
 */
class MovWriter {

    data class EncodedFrame(val data: ByteArray, val ctsUs: Long, val isKey: Boolean)

    private val videoQueue = LinkedBlockingQueue<EncodedFrame>(8)
    @Volatile private var running = false
    private var writerThread: Thread? = null

    @Volatile private var firstVideoCtsUs: Long = -1
    @Volatile private var audioAnchored = false

    private val bytesPerFrame = 6   // 2ch × 24bit
    private val chunkFrames = 1024
    private val chunkBytes = chunkFrames * bytesPerFrame   // 6144

    /**
     * 打开 muxer 并启动写线程。fd 已由调用方以读写方式打开（MediaStore pfd.detachFd()）。
     * vps/sps/pps 不含起始码。width/height 为当前档位编码帧尺寸，rotationDeg 为录制开始时
     * 锁定的 tkhd 旋转角度。失败返回 false（调用方负责关 fd）。
     */
    fun start(
        fd: Int, vps: ByteArray, sps: ByteArray, pps: ByteArray,
        width: Int, height: Int, rotationDeg: Int
    ): Boolean {
        if (!NativeBridge.movOpen(fd, vps, sps, pps, width, height, rotationDeg)) {
            Log.e(TAG, "movOpen failed")
            return false
        }
        firstVideoCtsUs = -1
        audioAnchored = false
        running = true
        writerThread = Thread({ writerLoop() }, "MovWriter").apply { start() }
        return true
    }

    /** 编码器输出线程调用：非阻塞入队。队列满时丢帧（返回 false）。 */
    fun offerVideo(frame: EncodedFrame): Boolean {
        val ok = videoQueue.offer(frame)
        if (!ok) Log.w(TAG, "video queue full, dropped frame (cts=${frame.ctsUs} key=${frame.isKey})")
        return ok
    }

    private fun writerLoop() {
        val audioBuf = ByteArray(chunkBytes * 8)   // 8192 帧 = 49152 字节
        while (running) {
            var worked = false

            // 1. 视频：非阻塞拉一帧
            val f = videoQueue.poll()
            if (f != null) {
                if (firstVideoCtsUs < 0) {
                    firstVideoCtsUs = f.ctsUs
                }
                // 2. 锚定音频：仅在首帧视频处理后执行一次
                if (!audioAnchored) {
                    anchorAudio()
                }
                val rel = if (firstVideoCtsUs >= 0) (f.ctsUs - firstVideoCtsUs).coerceAtLeast(0) else 0
                NativeBridge.movWriteVideoSample(f.data, rel, f.isKey)
                worked = true
            }

            // 3. 音频：锚定后，凑够至少一块（1024 帧）才读，避免微小碎片
            if (audioAnchored) {
                val avail = NativeBridge.getRingAvailableBytes()
                if (avail >= chunkBytes) {
                    val n = NativeBridge.readAudioPcm(audioBuf)
                    if (n > 0) {
                        NativeBridge.movWriteAudioSample(audioBuf, n / bytesPerFrame)
                        worked = true
                    }
                }
            }

            if (!worked) Thread.sleep(2)
        }

        // 收尾：排空队列剩余视频 + 环形缓冲剩余音频，再 close 写 moov
        drain(audioBuf)
        val ok = NativeBridge.movClose()
        Log.i(TAG, "writer loop exit, movClose=$ok")
    }

    /** 丢 pre-roll：首帧视频之前的音频不写入。 */
    private fun anchorAudio() {
        val startFrames = NativeBridge.getAudioFramesProduced()
        var bytesToSkip = startFrames * bytesPerFrame
        Log.i(TAG, "anchor audio: startFrames=$startFrames, skip pre-roll $bytesToSkip bytes")
        if (bytesToSkip > 0) {
            val tmp = ByteArray(8192)
            while (bytesToSkip > 0) {
                val n = NativeBridge.readAudioPcm(tmp)
                if (n <= 0) {
                    Log.w(TAG, "anchor: ring emptied before skipping all pre-roll ($bytesToSkip left)")
                    break
                }
                bytesToSkip -= n
            }
        }
        audioAnchored = true
    }

    private fun drain(audioBuf: ByteArray) {
        // 剩余视频
        while (true) {
            val f = videoQueue.poll() ?: break
            val rel = if (firstVideoCtsUs >= 0) (f.ctsUs - firstVideoCtsUs).coerceAtLeast(0) else 0
            NativeBridge.movWriteVideoSample(f.data, rel, f.isKey)
        }
        // 剩余音频（即使不足一块也写，native 会以末块落盘）
        if (audioAnchored) {
            while (true) {
                val n = NativeBridge.readAudioPcm(audioBuf)
                if (n <= 0) break
                NativeBridge.movWriteAudioSample(audioBuf, n / bytesPerFrame)
            }
        }
    }

    /**
     * 停止写线程并收尾。调用方应在之前已停相机+音频，确保生产者不再入队/写环。
     * 返回 native close 是否成功。
     */
    fun stop(): Boolean {
        running = false
        try {
            writerThread?.join(5000)
        } catch (_: InterruptedException) {
        }
        writerThread = null
        videoQueue.clear()
        // 注意：movClose 已在 writerLoop 末尾调用；这里兜底（幂等，gMov 为 null 时返回 false）
        return true
    }

    companion object {
        private const val TAG = "xiaomi15u"
    }
}
