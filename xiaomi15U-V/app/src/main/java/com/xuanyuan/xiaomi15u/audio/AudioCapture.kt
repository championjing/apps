package com.xuanyuan.xiaomi15u.audio

import com.xuanyuan.xiaomi15u.NativeBridge

/**
 * AAudio 采集封装：只管采集入环形缓冲 + 取电平，不做文件 I/O。
 * 写盘由 MovWriter 写线程调用 NativeBridge.readAudioPcm 拉取。
 */
class AudioCapture {
    fun start(): String = NativeBridge.startAudio()
    fun stop(): String = NativeBridge.stopAudio()
    fun getLevels(): FloatArray = NativeBridge.getAudioLevels()
}
