// 从 mp4/mov 中提取 hvcC box 载荷并以 hex 打印（用于和 ffmpeg 参考文件字节对比）。
// 用法: extract_hvcC <file.mov>
#include <cstdio>
#include <cstdint>
#include <vector>
#include <string>
#include <fcntl.h>
#include <unistd.h>
#include <sys/stat.h>

static std::vector<uint8_t> readFile(const char* path) {
    FILE* f = fopen(path, "rb");
    if (!f) return {};
    fseek(f, 0, SEEK_END); long sz = ftell(f); fseek(f, 0, SEEK_SET);
    std::vector<uint8_t> b(sz);
    if (sz > 0) fread(b.data(), 1, sz, f);
    fclose(f);
    return b;
}

static uint32_t rd32(const uint8_t* p) {
    return (uint32_t(p[0]) << 24) | (uint32_t(p[1]) << 16) |
           (uint32_t(p[2]) << 8) | uint32_t(p[3]);
}
static uint64_t rd64(const uint8_t* p) {
    uint64_t v = 0;
    for (int i = 0; i < 8; i++) v = (v << 8) | p[i];
    return v;
}

static std::string fccStr(uint32_t t) {
    char s[5];
    s[0] = char((t >> 24) & 0xff); s[1] = char((t >> 16) & 0xff);
    s[2] = char((t >> 8) & 0xff); s[3] = char(t & 0xff); s[4] = 0;
    return s;
}

// 递归扫 box，找到 type 匹配的第一个，返回其载荷。
// 容错：若当前位置不构成合法 box（size 越界），滑过 1 字节继续——
// 这样能跳过 sample entry 固定头（如 hvc1 的 86 字节视觉字段）找到内嵌 box。
static bool findBox(const uint8_t* data, size_t len, uint32_t target,
                    const uint8_t*& outPayload, size_t& outLen) {
    size_t p = 0;
    while (p + 8 <= len) {
        uint32_t size = rd32(data + p);
        uint32_t type = rd32(data + p + 4);
        uint64_t boxSize = size;
        size_t hdr = 8;
        if (size == 1) {
            if (p + 16 > len) { p++; continue; }
            boxSize = rd64(data + p + 8);
            hdr = 16;
        } else if (size == 0) {
            boxSize = len - p;
        }
        // 合法性：size 需 >= 头长，且不越界（size==0 除外）
        bool valid = (size == 0) || (boxSize >= hdr && p + boxSize <= len);
        if (!valid) { p++; continue; } // 非 box 对齐字节，滑过
        const uint8_t* payload = data + p + hdr;
        size_t payloadLen = size_t(boxSize) - hdr;
        if (type == target) {
            outPayload = payload; outLen = payloadLen;
            return true;
        }
        // 只在已知容器 / sample entry 内递归（绝不递归进 mdat，避免在媒体数据里误匹配）
        static const uint32_t kContainers[] = {
            0x6D6F6F76, // moov
            0x7472616B, // trak
            0x6D646961, // mdia
            0x6D696E66, // minf
            0x7374626C, // stbl
            0x73747364, // stsd
            0x64696E66, // dinf
            0x65647473, // edts
            0x75647461, // udta
            0x68766331, // hvc1
            0x68766531, // hev1
            0x61766331, // avc1
            0x6D703461, // mp4a
            0x696E3234, // in24
        };
        bool isContainer = false;
        for (uint32_t c : kContainers) if (type == c) { isContainer = true; break; }
        (void)fccStr; // 保留工具函数
        if (isContainer && payloadLen >= 8) {
            if (findBox(payload, payloadLen, target, outPayload, outLen))
                return true;
        }
        if (size == 0) break;
        p += size_t(boxSize);
    }
    return false;
}

int main(int argc, char** argv) {
    if (argc < 2) { fprintf(stderr, "usage: %s <file>\n", argv[0]); return 1; }
    auto file = readFile(argv[1]);
    const uint8_t* pl = nullptr; size_t plLen = 0;
    if (!findBox(file.data(), file.size(), 0x68766343 /*hvcC*/, pl, plLen)) {
        fprintf(stderr, "hvcC not found\n"); return 2;
    }
    printf("hvcC len=%zu\n", plLen);
    for (size_t i = 0; i < plLen; i++) {
        printf("%02x", pl[i]);
        if ((i & 15) == 15) printf("\n"); else printf(" ");
    }
    if (plLen & 15) printf("\n");
    return 0;
}
