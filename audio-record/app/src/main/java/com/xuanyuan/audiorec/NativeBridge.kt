package com.xuanyuan.audiorec

object NativeBridge {
    init {
        System.loadLibrary("aaudio_rec")
    }

    /** 返回协商信息，"OK" 开头表示成功 */
    external fun startRecording(fd: Int): String

    /** 停止并回填 WAV 头，返回统计 */
    external fun stopRecording(): String

    /** [peakL, peakR, rmsL, rmsR, clipL, clipR]，dBFS（-120 表示静音） */
    external fun getLevels(): FloatArray
}
