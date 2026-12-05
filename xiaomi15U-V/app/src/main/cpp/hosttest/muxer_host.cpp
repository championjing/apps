// 主机端测试：读 Annex-B .h265，按 AUD 切成帧，合成 24-bit 正弦音频，mux 成 .mov
// 用法: muxer_host <in.h265> <out.mov> [fps] [rotation_deg]
#include "../mov_muxer.h"
#include "../nal_parse.h"

#include <cstdio>
#include <cstdint>
#include <vector>
#include <cmath>
#include <fcntl.h>
#include <unistd.h>
#include <sys/stat.h>

static std::vector<uint8_t> readFile(const char* path) {
    FILE* f = fopen(path, "rb");
    if (!f) { perror("fopen"); return {}; }
    fseek(f, 0, SEEK_END); long sz = ftell(f); fseek(f, 0, SEEK_SET);
    std::vector<uint8_t> buf(sz);
    if (sz > 0) fread(buf.data(), 1, sz, f);
    fclose(f);
    return buf;
}

int main(int argc, char** argv) {
    if (argc < 3) { fprintf(stderr, "usage: %s <in.h265> <out.mov> [fps] [rotation_deg]\n", argv[0]); return 1; }
    int fps = (argc >= 4) ? atoi(argv[3]) : 30;
    int rotationDeg = (argc >= 5) ? atoi(argv[4]) : 0;

    auto file = readFile(argv[1]);
    if (file.empty()) { fprintf(stderr, "empty input\n"); return 1; }
    auto nalus = xuanyuan::splitNalus(file.data(), file.size());
    printf("NAL count: %zu\n", nalus.size());

    // 找 VPS/SPS/PPS
    const uint8_t *vps=nullptr, *sps=nullptr, *pps=nullptr;
    size_t vpsL=0, spsL=0, ppsL=0;
    for (auto& n : nalus) {
        int t = xuanyuan::naluTypeHe(n.data, n.size);
        if (t == 32 && !vps) { vps = n.data; vpsL = n.size; }
        else if (t == 33 && !sps) { sps = n.data; spsL = n.size; }
        else if (t == 34 && !pps) { pps = n.data; ppsL = n.size; }
    }
    if (!vps || !sps || !pps) { fprintf(stderr, "missing VPS/SPS/PPS\n"); return 1; }

    xuanyuan::SpsInfo si; xuanyuan::parseSpsInfo(sps, spsL, si);
    printf("SPS: profile=%u level=%u temporal=%u nested=%u\n",
           si.profile_idc, si.level_idc, si.num_temporal_layers, si.temporal_id_nested);

    // 宽高 host 测试固定 320x240（testsrc），实际由调用方保证与 h265 一致
    xuanyuan::HvcCConfig cfg;
    cfg.data = xuanyuan::buildHvcC(vps, vpsL, sps, spsL, pps, ppsL);
    cfg.width = 320; cfg.height = 240;
    cfg.rotationDeg = rotationDeg;
    printf("tkhd rotation: %d deg\n", rotationDeg);

    int fd = ::open(argv[2], O_RDWR | O_CREAT | O_TRUNC, 0644);
    if (fd < 0) { perror("open out"); return 1; }

    xuanyuan::MovWriter w;
    if (!w.open(fd, cfg, 48000, 2)) { fprintf(stderr, "open failed\n"); return 1; }

    // 按 AUD 分组为 access unit
    std::vector<std::vector<xuanyuan::NaluRef>> aus;
    std::vector<xuanyuan::NaluRef> cur;
    bool started = false;
    for (auto& n : nalus) {
        int t = xuanyuan::naluTypeHe(n.data, n.size);
        if (t == 35) { // AUD → 新 AU
            if (started) { aus.push_back(cur); cur.clear(); }
            started = true;
        }
        if (!started) {
            // AUD 之前的参数集先攒着，遇到第一个 AUD 时并入
            cur.push_back(n);
        } else {
            cur.push_back(n);
        }
    }
    if (!cur.empty()) aus.push_back(cur);
    printf("access units: %zu\n", aus.size());

    // 写视频
    int64_t frameIdx = 0;
    for (auto& au : aus) {
        // 判断是否关键帧：含 SPS 或 IDR(19/20/21)/BLA(16/17/18)/CRA(21)
        bool key = false;
        for (auto& n : au) {
            int t = xuanyuan::naluTypeHe(n.data, n.size);
            if (t == 33 || t == 19 || t == 20 || t == 21 || t == 16 || t == 17 || t == 18) { key = true; break; }
        }
        std::vector<std::vector<uint8_t>> nalBytes;
        for (auto& n : au) nalBytes.push_back(std::vector<uint8_t>(n.data, n.data + n.size));
        int64_t ctsUs = frameIdx * 1000000LL / fps;
        w.writeVideo(nalBytes, ctsUs, key);
        frameIdx++;
    }
    printf("video frames written: %llu\n", (unsigned long long)w.videoFrameCount());

    // 合成音频：长度对齐视频时长
    double durSec = double(frameIdx) / fps;
    size_t audioFrames = size_t(durSec * 48000.0);
    std::vector<uint8_t> pcm(audioFrames * 6); // 2ch * 3 bytes
    for (size_t i = 0; i < audioFrames; i++) {
        double t = double(i) / 48000.0;
        int32_t l = int32_t(std::sin(2 * M_PI * 440.0 * t) * 8000000.0);   // 440Hz L
        int32_t r = int32_t(std::sin(2 * M_PI * 880.0 * t) * 6000000.0);   // 880Hz R
        // 24-bit LE
        auto put24 = [](uint8_t* p, int32_t v) {
            int32_t s = std::max(-(1 << 23), std::min((1 << 23) - 1, v));
            p[0] = s & 0xff; p[1] = (s >> 8) & 0xff; p[2] = (s >> 16) & 0xff;
        };
        put24(&pcm[i * 6], l);
        put24(&pcm[i * 6 + 3], r);
    }
    w.writeAudioPcm24Le(pcm.data(), audioFrames);
    printf("audio frames written: %llu\n", (unsigned long long)w.audioFrameCount());

    if (!w.close()) { fprintf(stderr, "close failed\n"); return 1; }
    ::close(fd);
    printf("mdat bytes: %llu\n", (unsigned long long)w.mdatBytes());
    printf("OK: %s\n", argv[2]);
    return 0;
}
