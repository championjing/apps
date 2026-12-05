// AAudio 采集：48k/2ch/UNPROCESSED，降级链 I24_PACKED→FLOAT→I16。
// 统一转成 24bit packed LE PCM 写入环形缓冲（供 muxer 写线程拉取），不做文件 I/O。
#pragma once

#include <cstdint>
#include <string>

namespace aaudio_cap {

// 打开流并开始采集，返回协商信息（"OK ..." 开头为成功）
std::string start();

// 停止采集，返回统计（"STOPPED ..."）
std::string stop();

// 消费者拉取：填充 out[0..maxBytes)，返回实际字节数（非阻塞）
int readPcm(uint8_t* out, int maxBytes);

// 取窗口电平 [peakL, peakR, rmsL, rmsR, clipL, clipR]（dBFS，读后重置）
void getLevels(float out[6]);

// 自 start 以来已生产的 24bit-packed 总帧数（用于 M4 音画 PTS 对齐）
int64_t framesProduced();

// 环形缓冲当前可读字节数（写线程判断是否凑够一块音频）
size_t ringAvailableBytes();

}  // namespace aaudio_cap
