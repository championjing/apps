/* SPDX-License-Identifier: Apache-2.0 */
/* Copyright 2026 OpenCineCam contributors */
/* Ported from xiaomi15U-V, where the path was verified on the Mi 15 Ultra. */
// NAL 解析实现
#include "nal_parse.h"
#include <cstring>

namespace xuanyuan {

static int leadingZeroBytesAt(const uint8_t* data, size_t len, size_t pos) {
    int z = 0;
    while (pos + z < len && data[pos + z] == 0) z++;
    return z;
}

size_t findStartCode(const uint8_t* data, size_t len, size_t startAt) {
    size_t i = startAt;
    while (i < len) {
        if (data[i] == 0) {
            int z = leadingZeroBytesAt(data, len, i);
            size_t scEnd = i + z;
            if (scEnd < len && data[scEnd] == 1 && z >= 2) {
                return i; // 指向起始码首个 00
            }
            i = scEnd + 1;
        } else {
            i++;
        }
    }
    return len;
}

std::vector<NaluRef> splitNalus(const uint8_t* data, size_t len) {
    std::vector<NaluRef> out;
    size_t pos = 0;
    while (pos < len) {
        size_t sc = findStartCode(data, len, pos);
        if (sc >= len) break;
        // 跳过起始码本身：数 00 个数 + 1
        int z = 0;
        while (sc + z < len && data[sc + z] == 0) z++;
        size_t payloadStart = sc + z + 1; // 越过 01
        if (payloadStart > len) break;
        // 下一个起始码位置
        size_t nextSc = findStartCode(data, len, payloadStart);
        size_t payloadEnd = nextSc;
        // 去掉 NAL 之间/末尾的填充零（trailing zero bytes 属于下一个起始码，已被排除；
        // 但本 NAL 末尾若有 00 00 会被算作下一个起始码的前缀——findStartCode 从 payloadStart
        // 搜，会把紧跟的 00 00 01 正确识别，所以 payloadEnd 是干净的）。
        if (payloadEnd > payloadStart) {
            out.push_back({data + payloadStart, payloadEnd - payloadStart});
        }
        pos = nextSc;
        if (nextSc <= sc) break; // 防死循环
    }
    return out;
}

NaluRef stripStartCode(const uint8_t* data, size_t len) {
    if (len >= 4 && data[0] == 0 && data[1] == 0 && data[2] == 0 && data[3] == 1) {
        return {data + 4, len - 4};
    }
    if (len >= 3 && data[0] == 0 && data[1] == 0 && data[2] == 1) {
        return {data + 3, len - 3};
    }
    return {data, len};
}

// 剥离 HEVC NAL 中的防竞争字节（00 00 03 → 00 00），返回清理后的副本。
// 解析 SPS 字段前必须先做这步，否则 03 会让后续字段偏移错位。
static std::vector<uint8_t> stripEmuPrevention(const uint8_t* d, size_t n) {
    std::vector<uint8_t> out;
    out.reserve(n);
    for (size_t i = 0; i < n; i++) {
        if (i + 2 < n && d[i] == 0 && d[i + 1] == 0 && d[i + 2] == 3) {
            out.push_back(0); out.push_back(0);
            i += 2; // 跳过 03（循环末尾的 i++ 再推进一格）
        } else {
            out.push_back(d[i]);
        }
    }
    return out;
}

// 裁掉 NAL 末尾的 RBSP 零填充字节（stop bit 之后的纯 0x00）。
// ffmpeg 在写 hvcC 时会做同样裁剪，保持字节一致。
static std::vector<uint8_t> trimTrailingZeros(const uint8_t* d, size_t n) {
    size_t end = n;
    while (end > 2 && d[end - 1] == 0) end--; // 至少保留 NAL 头 2 字节
    return std::vector<uint8_t>(d, d + end);
}

bool parseSpsInfo(const uint8_t* sps, size_t len, SpsInfo& out) {
    auto clean = stripEmuPrevention(sps, len);
    const uint8_t* s = clean.data();
    size_t n = clean.size();
    // SPS NAL: [0][1] = NAL header; [2] = SPS header byte; [3..] profile_tier_level
    if (n < 15) return false;
    out.profile_idc = s[3] & 0x1f;
    out.profile_space = (s[3] >> 6) & 0x3;
    out.tier_flag = (s[3] >> 5) & 0x1;
    out.profile_compat = (uint32_t(s[4]) << 24) | (uint32_t(s[5]) << 16) |
                         (uint32_t(s[6]) << 8) | uint32_t(s[7]);
    for (int i = 0; i < 6; i++) out.constraint[i] = s[8 + i];
    out.level_idc = s[14];
    out.num_temporal_layers = ((s[2] >> 1) & 0x7) + 1;
    out.temporal_id_nested = s[2] & 0x1;
    return true;
}

static void putU16(std::vector<uint8_t>& b, uint16_t v) {
    b.push_back(uint8_t(v >> 8)); b.push_back(uint8_t(v));
}
static void putU32(std::vector<uint8_t>& b, uint32_t v) {
    b.push_back(uint8_t(v >> 24)); b.push_back(uint8_t(v >> 16));
    b.push_back(uint8_t(v >> 8)); b.push_back(uint8_t(v));
}

std::vector<uint8_t> buildHvcC(const uint8_t* vps, size_t vpsLen,
                               const uint8_t* sps, size_t spsLen,
                               const uint8_t* pps, size_t ppsLen) {
    std::vector<uint8_t> b;
    SpsInfo si;
    if (!parseSpsInfo(sps, spsLen, si)) {
        // 解析失败时填保守默认值（仍可被多数播放器解析）
        si = {};
        si.profile_idc = 1;            // Main
        si.level_idc = 120;            // 4.0
        si.num_temporal_layers = 1;
        si.temporal_id_nested = 1;
    }
    b.push_back(1); // configurationVersion
    b.push_back(uint8_t((si.profile_space << 6) | (si.tier_flag << 5) | (si.profile_idc & 0x1f)));
    putU32(b, si.profile_compat);
    for (int i = 0; i < 6; i++) b.push_back(si.constraint[i]);
    b.push_back(si.level_idc);
    // min_spatial_segmentation_idc = 0，高 4 位保留为 1111 → 0xF0 0x00
    b.push_back(0xF0); b.push_back(0x00);
    // parallelismType = 0，高 6 位保留 111111 → 0xFC
    b.push_back(0xFC);
    // chromaFormatIdc = 1，高 6 位保留 → 0xFD
    b.push_back(0xFD);
    // bitDepthLumaMinus8 = 0，高 5 位保留 → 0xF8
    b.push_back(0xF8);
    // bitDepthChromaMinus8 = 0
    b.push_back(0xF8);
    putU16(b, 0); // avgFrameRate
    // constantFrameRate(2)=00 | numTemporalLayers(3) | temporalIdNested(1) | lengthSizeMinusOne(2)=11
    uint8_t b21 = uint8_t((si.num_temporal_layers & 0x7) << 3) |
                  uint8_t((si.temporal_id_nested & 1) << 2) | 0x3;
    b.push_back(b21);
    b.push_back(3); // numOfArrays = 3 (VPS, SPS, PPS)

    auto appendArray = [&](int nalType, const uint8_t* data, size_t n) {
        // 裁掉尾部零填充，与 ffmpeg 写 hvcC 的行为一致
        auto t = trimTrailingZeros(data, n);
        b.push_back(uint8_t(nalType & 0x3f)); // array_completeness=0, reserved=0, type（与 ffmpeg 一致）
        putU16(b, 1); // numNalus = 1
        putU16(b, uint16_t(t.size()));
        b.insert(b.end(), t.begin(), t.end());
    };
    appendArray(32, vps, vpsLen);
    appendArray(33, sps, spsLen);
    appendArray(34, pps, ppsLen);
    return b;
}

} // namespace xuanyuan
