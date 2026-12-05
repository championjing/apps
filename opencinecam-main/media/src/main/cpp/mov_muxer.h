/* SPDX-License-Identifier: Apache-2.0 */
/* Copyright 2026 OpenCineCam contributors */
/* Ported from xiaomi15U-V, where the path was verified on the Mi 15 Ultra. */
// 自写 MOV/MP4 muxer：hvc1 视频轨 + in24 24-bit PCM 音频轨。
// 设计：ftyp → 流式 mdat（64-bit largesize，关闭时回填）→ moov（结束时写）。
// 纯 POSIX（::write / ::lseek），macOS 主机与 Android NDK 通用。
#pragma once

#include <cstdint>
#include <vector>
#include <string>
#include <cstddef>

namespace xuanyuan {

struct HvcCConfig {
    std::vector<uint8_t> data; // HEVCDecoderConfigurationRecord（hvcC 载荷）
    uint32_t width = 0;
    uint32_t height = 0;
    // 视频轨 tkhd display matrix 的旋转角度（0/90/180/270）。
    // 编码帧恒为横向，竖握靠这个矩阵让播放器转正、成片显示 3:4。见 spec §14.5。
    // 默认 0 保持主机测试与既有调用行为不变。
    int rotationDeg = 0;
};

class MovWriter {
public:
    MovWriter();
    ~MovWriter();

    // 打开：写 ftyp + mdat 头（16 字节占位）。fd 已由调用方以读写方式打开。
    // 失败返回 false。
    bool open(int fd, const HvcCConfig& hvcC,
              uint32_t audioSampleRate = 48000, uint8_t audioChannels = 2);

    // 写一帧视频：nalus 为该 access unit 内所有 NAL（含/不含起始码均可，内部会剥离），
    // ctsUs 为该帧组合时间戳（微秒，编码器原始值即可，内部以首帧为 0 归一化）。
    // isKeyFrame：是否为关键帧（IDR/CRA）。
    void writeVideo(const std::vector<std::vector<uint8_t>>& nalus,
                    int64_t ctsUs, bool isKeyFrame);

    // Writes one access unit already framed as 4-byte big-endian length-prefixed NALs
    // (the MediaExtractor output of an MP4 HEVC track). Parameter-set NALs are filtered
    // exactly as writeVideo does; the bytes are otherwise copied untouched.
    void writeVideoLengthPrefixed(const uint8_t* data, size_t len,
                                  int64_t ctsUs, bool isKeyFrame);

    // 写音频：PCM_I24_PACKED 小端，交错 L/R（AAudio 原生格式）。
    // countFrames = 帧数（每帧 = channels 个 sample）。内部按 1024 帧切块落盘。
    void writeAudioPcm24Le(const uint8_t* data, size_t countFrames);

    // 收尾：回填 mdat largesize，写 moov，返回成功与否。调用后不可再写。
    bool close();

    // 统计
    uint64_t videoFrameCount() const { return vSizes_.size(); }
    uint64_t audioFrameCount() const { return aTotalFrames_; }
    uint64_t mdatBytes() const { return mdatContentSize_; }

private:
    bool writeFtyp();
    bool writeMdatHeader();
    bool writeAll(const uint8_t* data, size_t n);
    void patchMdatSize();

    // moov 构造
    std::vector<uint8_t> buildMoov();
    std::vector<uint8_t> buildVideoTrak();
    std::vector<uint8_t> buildAudioTrak();

    int fd_ = -1;
    std::vector<uint8_t> hvcC_;
    uint32_t width_ = 0, height_ = 0;
    int rotationDeg_ = 0;                       // 视频轨 tkhd 旋转角度，竖握 90° 族 / 横握 0（spec §14.9）
    uint32_t rotationMatrix_[9] = {0};           // 视频轨 display matrix（16.16 / 2.30 定点）
    uint32_t audioRate_ = 48000;
    uint8_t audioCh_ = 2;
    bool opened_ = false;
    bool closed_ = false;

    static constexpr uint64_t kFtypSize = 24;
    static constexpr uint64_t kMdatHeaderSize = 16; // size(4)+mdat(4)+largesize(8)
    static constexpr uint64_t kMdatContentStart = kFtypSize + kMdatHeaderSize; // 40
    static constexpr uint64_t kVideoTimescale = 90000;
    static constexpr size_t kAudioChunkFrames = 1024;

    uint64_t mdatContentSize_ = 0;

    // 视频样本表
    int64_t firstVideoCtsUs_ = -1;
    std::vector<uint32_t> vSizes_;    // 每样本字节数（含 4 字节长度前缀）
    std::vector<uint64_t> vOffsets_;  // 每样本文件偏移
    std::vector<int64_t> vCts90k_;    // 每样本 cts（90k 时基，首帧=0）
    std::vector<uint32_t> vKeyIdx_;   // 关键帧样本序号（1-based）

    // 音频样本表
    std::vector<uint64_t> aOffsets_;
    std::vector<uint32_t> aSizes_;
    std::vector<uint32_t> aChunkFrames_; // 每块帧数（绝大多数 1024，末块可能不足）
    uint64_t aTotalFrames_ = 0;
    std::vector<uint8_t> aPending_;     // 不足一块的暂存（24-bit LE 交错）
};

} // namespace xuanyuan
