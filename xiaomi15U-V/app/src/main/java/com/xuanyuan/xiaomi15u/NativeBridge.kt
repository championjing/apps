package com.xuanyuan.xiaomi15u

object NativeBridge {
    init {
        System.loadLibrary("xiaomi15u_native")
    }

    /** 开始 AAudio 采集入环形缓冲，返回协商信息（"OK" 开头为成功） */
    external fun startAudio(): String

    /** 停止采集，返回统计 */
    external fun stopAudio(): String

    /** [peakL, peakR, rmsL, rmsR, clipL, clipR]，dBFS（-120 静音），读后重置窗口 */
    external fun getAudioLevels(): FloatArray

    /** 从环形缓冲拉 PCM（24bit packed LE 立体声），返回实际字节数（非阻塞） */
    external fun readAudioPcm(buf: ByteArray): Int

    /** 自 start 以来生产的总帧数（M4 音画 PTS 对齐用） */
    external fun getAudioFramesProduced(): Long

    /** 环形缓冲当前可读字节数（24bit packed LE 立体声，每帧 6 字节） */
    external fun getRingAvailableBytes(): Int

    /**
     * 打开 MOV muxer：在 fd 上写 ftyp + mdat 头。vps/sps/pps 不含起始码。失败返回 false。
     * width/height 为编码帧尺寸（随档位变化）；rotationDeg 为视频轨 tkhd 旋转角度（0/90/180/270）。
     */
    external fun movOpen(
        fd: Int, vps: ByteArray, sps: ByteArray, pps: ByteArray,
        width: Int, height: Int, rotationDeg: Int
    ): Boolean

    /** 写一帧视频（Annex-B access unit，含/不含起始码均可，内部切分过滤）。ctsUs 已归零。 */
    external fun movWriteVideoSample(data: ByteArray, ctsUs: Long, isKey: Boolean)

    /** 写音频：data 为 24bit packed LE 立体声，frames 为帧数（每帧 6 字节）。内部按 1024 帧切块。 */
    external fun movWriteAudioSample(data: ByteArray, frames: Int)

    /** 收尾：回填 mdat 大小 + 写 moov。调用后不可再写。 */
    external fun movClose(): Boolean
}
