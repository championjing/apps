/* SPDX-License-Identifier: Apache-2.0 */
/* Copyright 2026 OpenCineCam contributors */
/* Ported from xiaomi15U-V, where the path was verified on the Mi 15 Ultra. */
// NAL 解析：HEVC Annex-B 切分 + hvcC 构造
// 纯 C++17，无平台依赖，可在 macOS 主机 / Android NDK 共用。
#pragma once

#include <cstdint>
#include <vector>
#include <cstddef>

namespace xuanyuan {

// 指向一段 NAL 数据（不含起始码）的引用，不持有内存。
struct NaluRef {
    const uint8_t* data;
    size_t size;
};

// 在 buffer 中找下一个 Annex-B 起始码（00 00 01 或 00 00 00 01）。
// 返回起始码的位置（指向第一个 00），没找到返回 len。
// startAt: 从该下标开始搜（含）。
size_t findStartCode(const uint8_t* data, size_t len, size_t startAt);

// 把一整段 Annex-B 字节流切成 NAL 单元列表（去掉起始码，保留 NAL 载荷）。
// 输入可能是一帧（一个 access unit）或多帧。
std::vector<NaluRef> splitNalus(const uint8_t* data, size_t len);

// 如果 data 开头带有 Annex-B 起始码，剥掉它，返回指向载荷的引用。
// 若没有起始码，原样返回。
NaluRef stripStartCode(const uint8_t* data, size_t len);

// HEVC NAL type = (data[0] >> 1) & 0x3f（data 为不含起始码的 NAL 首字节）。
inline int naluTypeHe(const uint8_t* data, size_t len) {
    if (len < 1) return -1;
    return (data[0] >> 1) & 0x3f;
}

// 判断该 NAL type 是否应写入 mdat（保留 VCL 0-31 + 前缀 SEI 39，丢弃 VPS/SPS/PPS/AUD 等）。
inline bool isNaluWrittenToMdat(int type) {
    return (type >= 0 && type <= 31) || type == 39;
}

// 从 SPS（不含起始码）解析 hvcC 所需字段。
struct SpsInfo {
    uint8_t profile_idc;        // 5 bit
    uint8_t profile_space;      // 2 bit
    uint8_t tier_flag;          // 1 bit
    uint32_t profile_compat;    // 32 bit
    uint8_t constraint[6];      // 48 bit
    uint8_t level_idc;
    uint8_t num_temporal_layers;
    uint8_t temporal_id_nested;
};
bool parseSpsInfo(const uint8_t* sps, size_t len, SpsInfo& out);

// 构造 HEVCDecoderConfigurationRecord（hvcC box 的载荷，不含 box 头）。
// vps/sps/pps 均为不含起始码的 NAL 载荷。chroma/bit_depth v1 固定 4:2:0 / 8-bit，
// 待真机验证若为 10-bit 再扩展解析。
std::vector<uint8_t> buildHvcC(const uint8_t* vps, size_t vpsLen,
                               const uint8_t* sps, size_t spsLen,
                               const uint8_t* pps, size_t ppsLen);

} // namespace xuanyuan
