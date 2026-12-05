/* SPDX-License-Identifier: Apache-2.0 */
/* Copyright 2026 OpenCineCam contributors */
/* Ported from xiaomi15U-V, where the path was verified on the Mi 15 Ultra. */
// MOV muxer 实现
#include "mov_muxer.h"
#include "nal_parse.h"

#include <unistd.h>
#include <cstring>
#include <algorithm>

namespace xuanyuan {

// ---------- 字节写入辅助 ----------
static void putU8(std::vector<uint8_t>& b, uint8_t v) { b.push_back(v); }
static void putU16(std::vector<uint8_t>& b, uint16_t v) {
    b.push_back(uint8_t(v >> 8)); b.push_back(uint8_t(v));
}
static void putU32(std::vector<uint8_t>& b, uint32_t v) {
    b.push_back(uint8_t(v >> 24)); b.push_back(uint8_t(v >> 16));
    b.push_back(uint8_t(v >> 8)); b.push_back(uint8_t(v));
}
static void putU64(std::vector<uint8_t>& b, uint64_t v) {
    for (int i = 7; i >= 0; i--) b.push_back(uint8_t((v >> (i * 8)) & 0xff));
}
static uint32_t fcc(char a, char b, char c, char d) {
    return (uint32_t(uint8_t(a)) << 24) | (uint32_t(uint8_t(b)) << 16) |
           (uint32_t(uint8_t(c)) << 8) | uint32_t(uint8_t(d));
}
static void appendVec(std::vector<uint8_t>& dst, const std::vector<uint8_t>& src) {
    dst.insert(dst.end(), src.begin(), src.end());
}

// 用已知内容构造一个 box：size 超 32 位上限时自动用 64-bit largesize。
static std::vector<uint8_t> makeBox(uint32_t type, const std::vector<uint8_t>& content) {
    std::vector<uint8_t> out;
    uint64_t size = 8ULL + content.size();
    if (size > 0xFFFFFFFEULL) {
        putU32(out, 1);
        putU32(out, type);
        putU64(out, size);
    } else {
        putU32(out, uint32_t(size));
        putU32(out, type);
    }
    appendVec(out, content);
    return out;
}

// 3x3 显示矩阵（identity），9 个 32-bit 定点：a,b,u,c,d,v,x,y,w
// a/b/c/d/x/y 为 16.16，u/v/w 为 2.30（w=1.0 → 0x40000000）
static const uint32_t kIdentityMatrix[9] = {
    0x00010000, 0, 0, 0, 0x00010000, 0, 0, 0, 0x40000000
};

// 按旋转角度生成 tkhd display matrix。编码帧恒为横向，竖握写 90° 让播放器转正。
// 16.16 定点：+1.0 = 0x00010000，-1.0 = 0xFFFF0000；w 恒为 2.30 的 1.0。
//
// 角度语义 = ffprobe displaymatrix 的 rotation（逆时针为正），已用 ffmpeg
// `-display_rotation 90` 生成的标准竖拍 MOV 做基准校准：
//   标准竖拍（ffprobe rotation=90）矩阵 = {0,-1,0, 1,0,0, 0,0,1}
// 这样 Kotlin 传 90 → 成片带业界标准竖拍标记，剪映/播放器转正为正立竖版。
static void makeRotationMatrix(int deg, uint32_t out[9]) {
    // 归一到 0/90/180/270
    int d = ((deg % 360) + 360) % 360;
    d = (d / 90) * 90;
    out[2] = 0; out[5] = 0; out[6] = 0; out[7] = 0; out[8] = 0x40000000;
    switch (d) {
        case 90:   // ffprobe rotation=90：a=0 b=-1 c=1 d=0（标准竖拍）
            out[0] = 0;          out[1] = 0xFFFF0000;
            out[3] = 0x00010000; out[4] = 0;
            break;
        case 180:  // ffprobe rotation=-180：a=-1 b=0 c=0 d=-1
            out[0] = 0xFFFF0000; out[1] = 0;
            out[3] = 0;          out[4] = 0xFFFF0000;
            break;
        case 270:  // ffprobe rotation=-90：a=0 b=1 c=-1 d=0
            out[0] = 0;          out[1] = 0x00010000;
            out[3] = 0xFFFF0000; out[4] = 0;
            break;
        default:   // 0°：identity
            for (int i = 0; i < 9; i++) out[i] = kIdentityMatrix[i];
            break;
    }
}

// ---------- MovWriter ----------
MovWriter::MovWriter() = default;
MovWriter::~MovWriter() {
    // 不自动 close（避免析构时写盘出错被吞）；调用方应显式 close。
}

bool MovWriter::writeAll(const uint8_t* data, size_t n) {
    size_t off = 0;
    while (off < n) {
        ssize_t w = ::write(fd_, data + off, n - off);
        if (w <= 0) return false;
        off += size_t(w);
    }
    return true;
}

bool MovWriter::writeFtyp() {
    uint8_t buf[kFtypSize] = {0};
    // size=24
    buf[0]=0; buf[1]=0; buf[2]=0; buf[3]=24;
    buf[4]='f'; buf[5]='t'; buf[6]='y'; buf[7]='p';
    buf[8]='q'; buf[9]='t'; buf[10]=' '; buf[11]=' '; // major 'qt  '
    // minor=0
    buf[12]=buf[13]=buf[14]=buf[15]=0;
    // compatible 'isom'
    buf[16]='i'; buf[17]='s'; buf[18]='o'; buf[19]='m';
    // compatible 'mp42'
    buf[20]='m'; buf[21]='p'; buf[22]='4'; buf[23]='2';
    return writeAll(buf, sizeof(buf));
}

bool MovWriter::writeMdatHeader() {
    uint8_t buf[kMdatHeaderSize] = {0};
    // size=1 → 64-bit largesize
    buf[0]=0; buf[1]=0; buf[2]=0; buf[3]=1;
    buf[4]='m'; buf[5]='d'; buf[6]='a'; buf[7]='t';
    // largesize 占位（8 字节），close 时回填
    return writeAll(buf, sizeof(buf));
}

bool MovWriter::open(int fd, const HvcCConfig& hvcC, uint32_t audioSampleRate, uint8_t audioChannels) {
    if (opened_ || fd < 0) return false;
    if (hvcC.data.empty() || hvcC.width == 0 || hvcC.height == 0) return false;
    fd_ = fd;
    hvcC_ = hvcC.data;
    width_ = hvcC.width;
    height_ = hvcC.height;
    rotationDeg_ = hvcC.rotationDeg;
    // 竖握写 90° 族角度、横握 0：编码帧恒为横向满幅，方向由 display matrix 表达（spec §14.9）。
    makeRotationMatrix(rotationDeg_, rotationMatrix_);
    audioRate_ = audioSampleRate;
    audioCh_ = audioChannels;
    if (!writeFtyp()) return false;
    if (!writeMdatHeader()) return false;
    opened_ = true;
    return true;
}

void MovWriter::writeVideo(const std::vector<std::vector<uint8_t>>& nalus,
                           int64_t ctsUs, bool isKeyFrame) {
    if (!opened_ || closed_) return;
    if (firstVideoCtsUs_ < 0) firstVideoCtsUs_ = ctsUs;

    // 构造本样本（4 字节长度前缀 + NAL 载荷），过滤掉 VPS/SPS/PPS/AUD/EOS 等
    std::vector<uint8_t> sample;
    for (const auto& n : nalus) {
        NaluRef r = stripStartCode(n.data(), n.size());
        int t = naluTypeHe(r.data, r.size);
        if (!isNaluWrittenToMdat(t)) continue;
        // 4 字节长度前缀（lengthSizeMinusOne=3）
        sample.push_back(uint8_t((r.size >> 24) & 0xff));
        sample.push_back(uint8_t((r.size >> 16) & 0xff));
        sample.push_back(uint8_t((r.size >> 8) & 0xff));
        sample.push_back(uint8_t(r.size & 0xff));
        sample.insert(sample.end(), r.data, r.data + r.size);
    }
    if (sample.empty()) return;

    uint64_t offset = kMdatContentStart + mdatContentSize_;
    if (!writeAll(sample.data(), sample.size())) return;
    mdatContentSize_ += sample.size();

    vSizes_.push_back(uint32_t(sample.size()));
    vOffsets_.push_back(offset);
    int64_t relUs = ctsUs - firstVideoCtsUs_;
    if (relUs < 0) relUs = 0;
    int64_t cts90k = (relUs * int64_t(kVideoTimescale) + 500000) / 1000000; // 四舍五入
    vCts90k_.push_back(cts90k);
    if (isKeyFrame) vKeyIdx_.push_back(uint32_t(vSizes_.size())); // 1-based
}

void MovWriter::writeVideoLengthPrefixed(const uint8_t* data, size_t len,
                                         int64_t ctsUs, bool isKeyFrame) {
    if (!opened_ || closed_ || data == nullptr) return;
    if (firstVideoCtsUs_ < 0) firstVideoCtsUs_ = ctsUs;

    std::vector<uint8_t> sample;
    size_t pos = 0;
    while (pos + 4 <= len) {
        const size_t n = (size_t(data[pos]) << 24) | (size_t(data[pos + 1]) << 16) |
                         (size_t(data[pos + 2]) << 8) | size_t(data[pos + 3]);
        pos += 4;
        if (n == 0 || pos + n > len) break;
        const int type = naluTypeHe(data + pos, n);
        if (isNaluWrittenToMdat(type)) {
            sample.push_back(uint8_t((n >> 24) & 0xff));
            sample.push_back(uint8_t((n >> 16) & 0xff));
            sample.push_back(uint8_t((n >> 8) & 0xff));
            sample.push_back(uint8_t(n & 0xff));
            sample.insert(sample.end(), data + pos, data + pos + n);
        }
        pos += n;
    }
    if (sample.empty()) return;

    const uint64_t offset = kMdatContentStart + mdatContentSize_;
    if (!writeAll(sample.data(), sample.size())) return;
    mdatContentSize_ += sample.size();

    vSizes_.push_back(uint32_t(sample.size()));
    vOffsets_.push_back(offset);
    int64_t relUs = ctsUs - firstVideoCtsUs_;
    if (relUs < 0) relUs = 0;
    const int64_t cts90k = (relUs * int64_t(kVideoTimescale) + 500000) / 1000000;
    vCts90k_.push_back(cts90k);
    if (isKeyFrame) vKeyIdx_.push_back(uint32_t(vSizes_.size()));
}

void MovWriter::writeAudioPcm24Le(const uint8_t* data, size_t countFrames) {
    if (!opened_ || closed_ || countFrames == 0) return;
    size_t bytesPerFrame = size_t(audioCh_) * 3;
    aPending_.insert(aPending_.end(), data, data + countFrames * bytesPerFrame);
    aTotalFrames_ += countFrames;

    size_t chunkBytes = kAudioChunkFrames * bytesPerFrame;
    while (aPending_.size() >= chunkBytes) {
        // 字节交换：S24_LE → S24_BE（in24 要求大端）
        std::vector<uint8_t> be(chunkBytes);
        const uint8_t* src = aPending_.data();
        for (size_t i = 0; i < chunkBytes; i += 3) {
            be[i] = src[i + 2];
            be[i + 1] = src[i + 1];
            be[i + 2] = src[i];
        }
        uint64_t offset = kMdatContentStart + mdatContentSize_;
        if (!writeAll(be.data(), be.size())) return;
        mdatContentSize_ += be.size();
        aOffsets_.push_back(offset);
        aSizes_.push_back(uint32_t(be.size()));
        aChunkFrames_.push_back(uint32_t(kAudioChunkFrames));
        aPending_.erase(aPending_.begin(), aPending_.begin() + chunkBytes);
    }
}

void MovWriter::patchMdatSize() {
    uint64_t largeSize = kMdatHeaderSize + mdatContentSize_;
    ::lseek(fd_, off_t(kFtypSize + 8), SEEK_SET); // 偏移 32：largesize 字段
    uint8_t be[8];
    for (int i = 0; i < 8; i++) be[i] = uint8_t((largeSize >> ((7 - i) * 8)) & 0xff); // 大端
    ::write(fd_, be, 8);
    ::lseek(fd_, 0, SEEK_END);
}

bool MovWriter::close() {
    if (!opened_ || closed_) return false;
    // 刷新剩余音频（不足一块）
    if (!aPending_.empty()) {
        size_t bytesPerFrame = size_t(audioCh_) * 3;
        size_t frames = aPending_.size() / bytesPerFrame;
        if (frames > 0) {
            std::vector<uint8_t> be(frames * bytesPerFrame);
            const uint8_t* src = aPending_.data();
            for (size_t i = 0; i < be.size(); i += 3) {
                be[i] = src[i + 2]; be[i + 1] = src[i + 1]; be[i + 2] = src[i];
            }
            uint64_t offset = kMdatContentStart + mdatContentSize_;
            if (!writeAll(be.data(), be.size())) return false;
            mdatContentSize_ += be.size();
            aOffsets_.push_back(offset);
            aSizes_.push_back(uint32_t(be.size()));
            aChunkFrames_.push_back(uint32_t(frames));
        }
        aPending_.clear();
    }

    patchMdatSize();

    // 写 moov（当前文件指针已在末尾）
    std::vector<uint8_t> moov = buildMoov();
    if (!writeAll(moov.data(), moov.size())) return false;
    closed_ = true;
    return true;
}

// ---------- box 构造 ----------
static std::vector<uint8_t> buildMvhd(uint32_t movieTimescale, uint64_t durationMovie) {
    std::vector<uint8_t> b;
    putU8(b, 1); putU8(b, 0); putU8(b, 0); putU8(b, 0); // version=1 flags=0
    putU64(b, 0); // creation
    putU64(b, 0); // modification
    putU32(b, movieTimescale);
    putU64(b, durationMovie);
    putU32(b, 0x00010000); // rate 1.0
    putU16(b, 0x0100); // volume 1.0
    putU16(b, 0); // reserved
    putU32(b, 0); putU32(b, 0); // reserved 8
    for (int i = 0; i < 9; i++) putU32(b, kIdentityMatrix[i]);
    for (int i = 0; i < 6; i++) putU32(b, 0); // pre_defined 24
    putU32(b, 3); // next_track_id
    return makeBox(fcc('m','v','h','d'), b);
}

// matrix：视频轨传握持方向的 display matrix，音频轨传 kIdentityMatrix（见 spec §14.9）。
// width/height 写编码帧尺寸；ffmpeg 标准竖拍文件同样如此，播放器按矩阵换算显示尺寸。
static std::vector<uint8_t> buildTkhd(uint32_t trackId, uint64_t durationMovie,
                                      uint16_t volume, uint32_t width, uint32_t height,
                                      const uint32_t matrix[9]) {
    std::vector<uint8_t> b;
    putU8(b, 1); putU8(b, 0); putU8(b, 0); putU8(b, 7); // version=1 flags=7
    putU64(b, 0); putU64(b, 0); // creation/modification
    putU32(b, trackId);
    putU32(b, 0); // reserved
    putU64(b, durationMovie);
    putU32(b, 0); putU32(b, 0); // reserved 8
    putU16(b, 0); // layer
    putU16(b, 0); // alternate_group
    putU16(b, volume);
    putU16(b, 0); // reserved
    for (int i = 0; i < 9; i++) putU32(b, matrix[i]);
    putU32(b, width << 16);
    putU32(b, height << 16);
    return makeBox(fcc('t','k','h','d'), b);
}

static std::vector<uint8_t> buildMdhd(uint32_t timescale, uint64_t duration, uint16_t lang) {
    std::vector<uint8_t> b;
    putU8(b, 1); putU8(b, 0); putU8(b, 0); putU8(b, 0);
    putU64(b, 0); putU64(b, 0);
    putU32(b, timescale);
    putU64(b, duration);
    putU16(b, lang);
    putU16(b, 0); // pre_defined
    return makeBox(fcc('m','d','h','d'), b);
}

static std::vector<uint8_t> buildHdlr(uint32_t handlerType, const char* name) {
    std::vector<uint8_t> b;
    putU8(b, 0); putU8(b, 0); putU8(b, 0); putU8(b, 0);
    putU32(b, 0); // pre_defined
    putU32(b, handlerType);
    for (int i = 0; i < 3; i++) putU32(b, 0); // reserved 12
    while (*name) { b.push_back(uint8_t(*name)); name++; }
    b.push_back(0); // null
    return makeBox(fcc('h','d','l','r'), b);
}

static std::vector<uint8_t> buildDref() {
    // url  box：self-contained
    std::vector<uint8_t> url;
    putU8(url, 0); putU8(url, 0); putU8(url, 0); putU8(url, 1); // version=0 flags=1
    auto urlBox = makeBox(fcc('u','r','l',' '), url);
    std::vector<uint8_t> b;
    putU8(b, 0); putU8(b, 0); putU8(b, 0); putU8(b, 0);
    putU32(b, 1); // entry_count
    appendVec(b, urlBox);
    return makeBox(fcc('d','r','e','f'), b);
}

static std::vector<uint8_t> buildVideoStsd(const std::vector<uint8_t>& hvcC, uint32_t w, uint32_t h) {
    std::vector<uint8_t> entry;
    // 6 reserved + 2 dref index
    for (int i = 0; i < 6; i++) putU8(entry, 0);
    putU16(entry, 1);
    // visual sample entry 70 bytes
    putU16(entry, 0); putU16(entry, 0); // pre_defined + reserved
    for (int i = 0; i < 12; i++) putU8(entry, 0); // pre_defined 12
    putU16(entry, uint16_t(w)); putU16(entry, uint16_t(h));
    putU32(entry, 0x00480000); putU32(entry, 0x00480000); // horiz/vert resolution 72dpi
    putU32(entry, 0); // reserved
    putU16(entry, 1); // frame_count
    // compressorname 32 bytes（首字节长度 0）
    for (int i = 0; i < 32; i++) putU8(entry, 0);
    putU16(entry, 0x0018); // depth
    putU16(entry, 0xFFFF); // pre_defined
    // 内嵌 hvcC box
    appendVec(entry, makeBox(fcc('h','v','c','C'), hvcC));
    auto sampleEntry = makeBox(fcc('h','v','c','1'), entry);

    std::vector<uint8_t> b;
    putU8(b, 0); putU8(b, 0); putU8(b, 0); putU8(b, 0);
    putU32(b, 1);
    appendVec(b, sampleEntry);
    return makeBox(fcc('s','t','s','d'), b);
}

static std::vector<uint8_t> buildAudioStsd(uint32_t sampleRate, uint8_t channels) {
    std::vector<uint8_t> entry;
    for (int i = 0; i < 6; i++) putU8(entry, 0);
    putU16(entry, 1);
    // sound sample entry 20 bytes
    putU16(entry, 0); putU16(entry, 0); // version + revision
    putU32(entry, 0); // vendor
    putU16(entry, channels);
    putU16(entry, 24); // samplesize
    putU16(entry, 0); putU16(entry, 0); // pre_defined + reserved
    putU32(entry, sampleRate << 16);
    auto sampleEntry = makeBox(fcc('i','n','2','4'), entry);

    std::vector<uint8_t> b;
    putU8(b, 0); putU8(b, 0); putU8(b, 0); putU8(b, 0);
    putU32(b, 1);
    appendVec(b, sampleEntry);
    return makeBox(fcc('s','t','s','d'), b);
}

// stts：传入 (count, delta) 对
static std::vector<uint8_t> buildStts(const std::vector<std::pair<uint32_t,uint32_t>>& entries) {
    std::vector<uint8_t> b;
    putU8(b, 0); putU8(b, 0); putU8(b, 0); putU8(b, 0);
    putU32(b, uint32_t(entries.size()));
    for (auto& e : entries) { putU32(b, e.first); putU32(b, e.second); }
    return makeBox(fcc('s','t','t','s'), b);
}

static std::vector<uint8_t> buildStscSingle() {
    std::vector<uint8_t> b;
    putU8(b, 0); putU8(b, 0); putU8(b, 0); putU8(b, 0);
    putU32(b, 1);
    putU32(b, 1); putU32(b, 1); putU32(b, 1); // first_chunk, samples_per_chunk, desc_index
    return makeBox(fcc('s','t','s','c'), b);
}

static std::vector<uint8_t> buildStsz(const std::vector<uint32_t>& sizes) {
    std::vector<uint8_t> b;
    putU8(b, 0); putU8(b, 0); putU8(b, 0); putU8(b, 0);
    putU32(b, 0); // sample_size = 0（使用表）
    putU32(b, uint32_t(sizes.size()));
    for (uint32_t s : sizes) putU32(b, s);
    return makeBox(fcc('s','t','s','z'), b);
}

static std::vector<uint8_t> buildCo64(const std::vector<uint64_t>& offsets) {
    std::vector<uint8_t> b;
    putU8(b, 0); putU8(b, 0); putU8(b, 0); putU8(b, 0);
    putU32(b, uint32_t(offsets.size()));
    for (uint64_t o : offsets) putU64(b, o);
    return makeBox(fcc('c','o','6','4'), b);
}

static std::vector<uint8_t> buildStss(const std::vector<uint32_t>& keyIdx) {
    if (keyIdx.empty()) return {};
    std::vector<uint8_t> b;
    putU8(b, 0); putU8(b, 0); putU8(b, 0); putU8(b, 0);
    putU32(b, uint32_t(keyIdx.size()));
    for (uint32_t idx : keyIdx) putU32(b, idx);
    return makeBox(fcc('s','t','s','s'), b);
}

// ctts：仅当存在非零偏移时构造
static std::vector<uint8_t> buildCttsIfNeeded(const std::vector<int64_t>& cts90k,
                                              const std::vector<int64_t>& dts90k) {
    std::vector<int64_t> off;
    off.reserve(cts90k.size());
    bool any = false;
    for (size_t i = 0; i < cts90k.size(); i++) {
        int64_t o = cts90k[i] - dts90k[i];
        if (o != 0) any = true;
        off.push_back(o);
    }
    if (!any) return {};
    // RLE
    std::vector<std::pair<uint32_t,int64_t>> rle;
    for (int64_t o : off) {
        if (!rle.empty() && rle.back().second == o) rle.back().first++;
        else rle.push_back({1, o});
    }
    std::vector<uint8_t> b;
    putU8(b, 0); putU8(b, 0); putU8(b, 0); putU8(b, 0);
    putU32(b, uint32_t(rle.size()));
    for (auto& e : rle) { putU32(b, e.first); putU32(b, uint32_t(e.second)); }
    return makeBox(fcc('c','t','t','s'), b);
}

std::vector<uint8_t> MovWriter::buildVideoTrak() {
    size_t n = vCts90k_.size();
    // stts：deltas（90k），RLE
    std::vector<int64_t> delta(n);
    for (size_t i = 0; i < n; i++) {
        if (i == 0) delta[i] = (n > 1) ? (vCts90k_[1] - vCts90k_[0]) : 3000;
        else delta[i] = vCts90k_[i] - vCts90k_[i - 1];
        if (delta[i] <= 0) delta[i] = 3000;
    }
    std::vector<std::pair<uint32_t,uint32_t>> sttsEntries;
    for (size_t i = 0; i < n; i++) {
        if (!sttsEntries.empty() && int64_t(sttsEntries.back().second) == delta[i])
            sttsEntries.back().first++;
        else sttsEntries.push_back({1, uint32_t(delta[i])});
    }
    // 计算 dts 用于 ctts
    std::vector<int64_t> dts90k(n, 0);
    int64_t acc = 0;
    for (size_t i = 0; i < n; i++) { dts90k[i] = acc; acc += delta[i]; }

    int64_t vDuration90k = (n > 0) ? (dts90k.back() + delta.back()) : 0;
    uint64_t vDurationMs = uint64_t((vDuration90k * 1000ULL + kVideoTimescale / 2) / kVideoTimescale);

    std::vector<uint8_t> stbl2;
    appendVec(stbl2, buildVideoStsd(hvcC_, width_, height_));
    appendVec(stbl2, buildStts(sttsEntries));
    appendVec(stbl2, buildStscSingle());
    appendVec(stbl2, buildStsz(vSizes_));
    appendVec(stbl2, buildCo64(vOffsets_));
    auto stss = buildStss(vKeyIdx_);
    appendVec(stbl2, stss);
    auto ctts = buildCttsIfNeeded(vCts90k_, dts90k);
    appendVec(stbl2, ctts);

    std::vector<uint8_t> dinf;
    appendVec(dinf, buildDref());
    auto dinfBox = makeBox(fcc('d','i','n','f'), dinf);

    std::vector<uint8_t> vmhd;
    putU8(vmhd, 0); putU8(vmhd, 0); putU8(vmhd, 0); putU8(vmhd, 1); // flags=1
    putU16(vmhd, 0); putU16(vmhd, 0); putU16(vmhd, 0); // graphicsmode + opcolor
    auto vmhdBox = makeBox(fcc('v','m','h','d'), vmhd);

    std::vector<uint8_t> minf;
    appendVec(minf, vmhdBox);
    appendVec(minf, dinfBox);
    appendVec(minf, makeBox(fcc('s','t','b','l'), stbl2));
    auto minfBox = makeBox(fcc('m','i','n','f'), minf);

    std::vector<uint8_t> mdia;
    appendVec(mdia, buildMdhd(uint32_t(kVideoTimescale), uint64_t(vDuration90k), 0x55C4));
    appendVec(mdia, buildHdlr(fcc('v','i','d','e'), "VideoHandler"));
    appendVec(mdia, minfBox);
    auto mdiaBox = makeBox(fcc('m','d','i','a'), mdia);

    std::vector<uint8_t> trak;
    // 视频轨：写 tkhd display matrix（竖握 90° / 横握 0°），成片比例随方向变
    appendVec(trak, buildTkhd(1, vDurationMs, 0, width_, height_, rotationMatrix_));
    appendVec(trak, mdiaBox);
    return makeBox(fcc('t','r','a','k'), trak);
}

std::vector<uint8_t> MovWriter::buildAudioTrak() {
    size_t n = aChunkFrames_.size();
    // stts：全部 1024，末块可能不同
    std::vector<std::pair<uint32_t,uint32_t>> sttsEntries;
    for (size_t i = 0; i < n; i++) {
        uint32_t d = aChunkFrames_[i];
        if (!sttsEntries.empty() && sttsEntries.back().second == d)
            sttsEntries.back().first++;
        else sttsEntries.push_back({1, d});
    }
    uint64_t aDurFrames = aTotalFrames_;
    uint64_t aDurationMs = (audioRate_ > 0) ? (aDurFrames * 1000ULL + audioRate_ / 2) / audioRate_ : 0;

    std::vector<uint8_t> stbl;
    appendVec(stbl, buildAudioStsd(audioRate_, audioCh_));
    appendVec(stbl, buildStts(sttsEntries));
    appendVec(stbl, buildStscSingle());
    appendVec(stbl, buildStsz(aSizes_));
    appendVec(stbl, buildCo64(aOffsets_));

    std::vector<uint8_t> dinf;
    appendVec(dinf, buildDref());
    auto dinfBox = makeBox(fcc('d','i','n','f'), dinf);

    std::vector<uint8_t> smhd;
    putU8(smhd, 0); putU8(smhd, 0); putU8(smhd, 0); putU8(smhd, 0);
    putU16(smhd, 0); putU16(smhd, 0); // balance + reserved
    auto smhdBox = makeBox(fcc('s','m','h','d'), smhd);

    std::vector<uint8_t> minf;
    appendVec(minf, smhdBox);
    appendVec(minf, dinfBox);
    appendVec(minf, makeBox(fcc('s','t','b','l'), stbl));
    auto minfBox = makeBox(fcc('m','i','n','f'), minf);

    std::vector<uint8_t> mdia;
    appendVec(mdia, buildMdhd(audioRate_, aDurFrames, 0x55C4));
    appendVec(mdia, buildHdlr(fcc('s','o','u','n'), "SoundHandler"));
    appendVec(mdia, minfBox);
    auto mdiaBox = makeBox(fcc('m','d','i','a'), mdia);

    std::vector<uint8_t> trak;
    // 音频轨：无旋转，单位矩阵
    appendVec(trak, buildTkhd(2, aDurationMs, 0x0100, 0, 0, kIdentityMatrix));
    appendVec(trak, mdiaBox);
    return makeBox(fcc('t','r','a','k'), trak);
}

std::vector<uint8_t> MovWriter::buildMoov() {
    auto vTrak = buildVideoTrak();
    auto aTrak = buildAudioTrak();

    // movie duration = max(video ms, audio ms)
    // 从两个 trak 里提取毫秒时长：重建一下
    size_t n = vCts90k_.size();
    int64_t acc = 0;
    int64_t lastDelta = 3000;
    for (size_t i = 0; i < n; i++) {
        int64_t d = (i == 0) ? ((n > 1) ? (vCts90k_[1] - vCts90k_[0]) : 3000)
                             : (vCts90k_[i] - vCts90k_[i - 1]);
        if (d <= 0) d = 3000;
        acc += d; lastDelta = d;
    }
    (void)lastDelta;
    uint64_t vDurationMs = uint64_t((acc * 1000ULL + kVideoTimescale / 2) / kVideoTimescale);
    uint64_t aDurationMs = (audioRate_ > 0) ? (aTotalFrames_ * 1000ULL + audioRate_ / 2) / audioRate_ : 0;
    uint64_t movieDurationMs = std::max<uint64_t>(vDurationMs, aDurationMs);
    if (movieDurationMs == 0) movieDurationMs = 1;

    auto mvhd = buildMvhd(1000, movieDurationMs);

    std::vector<uint8_t> moov;
    appendVec(moov, mvhd);
    appendVec(moov, vTrak);
    appendVec(moov, aTrak);
    return makeBox(fcc('m','o','o','v'), moov);
}

} // namespace xuanyuan
