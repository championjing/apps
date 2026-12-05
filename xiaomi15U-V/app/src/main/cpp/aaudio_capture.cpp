// 移植自 audio-record（已在小米 15 Ultra 真机验证 48k/24bit 零丢帧）。
// 改动：不再写 WAV；把转换后的 24bit packed LE PCM 写入环形缓冲，并计量电平。
#include "aaudio_capture.h"
#include "ringbuf.h"

#include <aaudio/AAudio.h>
#include <android/log.h>

#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <thread>
#include <vector>

#define TAG "xiaomi15u"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

std::atomic<bool> gRunning{false};
std::thread gThread;
AAudioStream* gStream = nullptr;

int gChannels = 2;
int gSampleRate = 48000;
int gSrcFormat = AAUDIO_FORMAT_PCM_I24_PACKED;

// 环形缓冲：4MB（≈14.5s @ 48k/2ch/24bit），防写盘瞬时卡顿丢音频。上取 2 的幂 = 4194304。
RingBuffer gRing(4 * 1024 * 1024);
std::atomic<int64_t> gFramesProduced{0};

// 电平计量（读后重置，天然窗口峰值）
std::atomic<float> gPeakL{-120.f}, gPeakR{-120.f};
std::atomic<float> gRmsL{-120.f}, gRmsR{-120.f};
std::atomic<int> gClipL{0}, gClipR{0};

std::string gInfo;

inline int32_t s24(const uint8_t* p) {
    int32_t v = p[0] | (p[1] << 8) | (p[2] << 16);
    if (v & 0x800000) v -= 0x1000000;
    return v;
}

inline float toDb(float normalized) {
    if (normalized <= 0.f) return -120.f;
    float db = 20.f * log10f(normalized);
    return db < -120.f ? -120.f : db;
}

void resetLevels() {
    gPeakL.store(-120.f); gPeakR.store(-120.f);
    gRmsL.store(-120.f); gRmsR.store(-120.f);
    gClipL.store(0); gClipR.store(0);
}

// 对 24bit packed 立体声块计量（L=c0, R=c1，单声道时 R 跟随 L）
void measure(const uint8_t* p, int64_t frames, int channels) {
    if (channels < 1 || frames <= 0) return;
    const int rc = channels > 1 ? 1 : 0;
    double sumL = 0, sumR = 0;
    int32_t pkL = 0, pkR = 0;
    for (int64_t i = 0; i < frames; i++) {
        const uint8_t* f = p + (size_t)i * channels * 3;
        int32_t l = s24(f);
        int32_t r = s24(f + rc * 3);
        int32_t al = l < 0 ? -l : l, ar = r < 0 ? -r : r;
        if (al > pkL) pkL = al;
        if (ar > pkR) pkR = ar;
        if (al >= 8388607) gClipL.fetch_add(1);
        if (ar >= 8388607) gClipR.fetch_add(1);
        sumL += (double)l * l;
        sumR += (double)r * r;
    }
    float pl = toDb((float)pkL / 8388608.f);
    float pr = toDb((float)pkR / 8388608.f);
    float rl = toDb(sqrtf((float)(sumL / frames)) / 8388608.f);
    float rr = toDb(sqrtf((float)(sumR / frames)) / 8388608.f);
    float prev;
    prev = gPeakL.load(); while (pl > prev && !gPeakL.compare_exchange_weak(prev, pl)) {}
    prev = gPeakR.load(); while (pr > prev && !gPeakR.compare_exchange_weak(prev, pr)) {}
    prev = gRmsL.load(); while (rl > prev && !gRmsL.compare_exchange_weak(prev, rl)) {}
    prev = gRmsR.load(); while (rr > prev && !gRmsR.compare_exchange_weak(prev, rr)) {}
}

// 把一帧样本转成 24bit packed LE 写入 dst，返回消费的源字节数
int convertFrame(const uint8_t* src, uint8_t* dst, int channels, int srcFormat) {
    if (srcFormat == AAUDIO_FORMAT_PCM_I24_PACKED) {
        std::memcpy(dst, src, (size_t)channels * 3);
        return channels * 3;
    }
    if (srcFormat == AAUDIO_FORMAT_PCM_FLOAT) {
        const float* in = (const float*)src;
        for (int c = 0; c < channels; c++) {
            float s = in[c];
            if (s > 1.f) s = 1.f;
            if (s < -1.f) s = -1.f;
            int32_t v = (int32_t)(s * 8388607.f);
            dst[c * 3 + 0] = (uint8_t)(v & 0xFF);
            dst[c * 3 + 1] = (uint8_t)((v >> 8) & 0xFF);
            dst[c * 3 + 2] = (uint8_t)((v >> 16) & 0xFF);
        }
        return channels * 3;
    }
    // I16
    const int16_t* in = (const int16_t*)src;
    for (int c = 0; c < channels; c++) {
        int32_t v = (int32_t)in[c] * 256;
        dst[c * 3 + 0] = (uint8_t)(v & 0xFF);
        dst[c * 3 + 1] = (uint8_t)((v >> 8) & 0xFF);
        dst[c * 3 + 2] = (uint8_t)((v >> 16) & 0xFF);
    }
    return channels * 3;
}

int srcBytesPerSample(int fmt) {
    if (fmt == AAUDIO_FORMAT_PCM_FLOAT) return 4;
    if (fmt == AAUDIO_FORMAT_PCM_I24_PACKED) return 3;
    return 2;
}

void recordLoop() {
    const int framesPerRead = gSampleRate / 100;  // 10ms
    const int srcFrameBytes = gChannels * srcBytesPerSample(gSrcFormat);
    std::vector<uint8_t> srcBuf((size_t)framesPerRead * srcFrameBytes);
    std::vector<uint8_t> dstBuf((size_t)framesPerRead * gChannels * 3);

    while (gRunning.load()) {
        aaudio_result_t r = AAudioStream_read(
                gStream, srcBuf.data(), framesPerRead, 1000000000LL);
        if (r < 0) {
            LOGE("AAudioStream_read failed: %d", (int)r);
            gRunning.store(false);
            break;
        }
        if (r == 0) continue;
        int64_t frames = r;
        const uint8_t* s = srcBuf.data();
        uint8_t* d = dstBuf.data();
        for (int64_t i = 0; i < frames; i++) {
            s += convertFrame(s, d, gChannels, gSrcFormat);
            d += gChannels * 3;
        }
        size_t total = (size_t)frames * gChannels * 3;
        size_t written = gRing.write(dstBuf.data(), total);
        if (written != total) {
            LOGE("ring buffer overflow: wanted %zu wrote %zu (writer stalled)", total, written);
        }
        measure(dstBuf.data(), frames, gChannels);
        gFramesProduced.fetch_add(frames);
    }
}

const char* fmtName(int fmt) {
    switch (fmt) {
        case AAUDIO_FORMAT_PCM_I24_PACKED: return "PCM_I24_PACKED";
        case AAUDIO_FORMAT_PCM_FLOAT: return "PCM_FLOAT";
        case AAUDIO_FORMAT_PCM_I16: return "PCM_I16";
        default: return "OTHER";
    }
}

}  // namespace

namespace aaudio_cap {

std::string start() {
    if (gRunning.load()) return "[ERR] already recording";

    AAudioStreamBuilder* builder = nullptr;
    aaudio_result_t res = AAudio_createStreamBuilder(&builder);
    if (res != AAUDIO_OK) return "[ERR] create builder failed";

    AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_INPUT);
    AAudioStreamBuilder_setSampleRate(builder, 48000);
    AAudioStreamBuilder_setChannelCount(builder, 2);
    AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_EXCLUSIVE);
    AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setInputPreset(builder, AAUDIO_INPUT_PRESET_UNPROCESSED);

    // 降级链：I24_PACKED -> FLOAT -> I16
    const int tryFormats[] = {
            AAUDIO_FORMAT_PCM_I24_PACKED,
            AAUDIO_FORMAT_PCM_FLOAT,
            AAUDIO_FORMAT_PCM_I16,
    };
    res = AAUDIO_ERROR_INVALID_FORMAT;
    for (int fmt : tryFormats) {
        AAudioStreamBuilder_setFormat(builder, fmt);
        res = AAudioStreamBuilder_openStream(builder, &gStream);
        LOGI("openStream try fmt=%s -> result=%d", fmtName(fmt), (int)res);
        if (res == AAUDIO_OK) {
            gSrcFormat = fmt;
            break;
        }
        gStream = nullptr;
    }
    AAudioStreamBuilder_delete(builder);
    if (res != AAUDIO_OK) {
        char msg[128];
        std::snprintf(msg, sizeof(msg), "[ERR] openStream failed: %d", (int)res);
        return msg;
    }

    gSampleRate = AAudioStream_getSampleRate(gStream);
    gChannels = AAudioStream_getChannelCount(gStream);
    aaudio_sharing_mode_t sharing = AAudioStream_getSharingMode(gStream);
    int32_t deviceId = AAudioStream_getDeviceId(gStream);
    int32_t actualFmt = AAudioStream_getFormat(gStream);

    LOGI("NEGOTIATED: rate=%d ch=%d fmt=%s sharing=%s device=%d",
         gSampleRate, gChannels, fmtName(actualFmt),
         sharing == AAUDIO_SHARING_MODE_EXCLUSIVE ? "EXCLUSIVE" : "SHARED",
         deviceId);

    res = AAudioStream_requestStart(gStream);
    if (res != AAUDIO_OK) {
        LOGE("requestStart failed: %d", (int)res);
        AAudioStream_close(gStream);
        gStream = nullptr;
        char msg[128];
        std::snprintf(msg, sizeof(msg), "[ERR] requestStart failed: %d", (int)res);
        return msg;
    }

    gFramesProduced.store(0);
    gRing.reset();
    resetLevels();

    gRunning.store(true);
    gThread = std::thread(recordLoop);

    char info[256];
    std::snprintf(info, sizeof(info),
                  "OK %dHz %dch %s %s dev=%d",
                  gSampleRate, gChannels, fmtName(actualFmt),
                  sharing == AAUDIO_SHARING_MODE_EXCLUSIVE ? "EXCLUSIVE" : "SHARED",
                  deviceId);
    gInfo = info;
    return gInfo;
}

std::string stop() {
    if (!gRunning.load() && gStream == nullptr) return "[WARN] not recording";
    gRunning.store(false);
    if (gThread.joinable()) gThread.join();

    if (gStream) {
        AAudioStream_requestStop(gStream);
        AAudioStream_close(gStream);
        gStream = nullptr;
    }
    int64_t frames = gFramesProduced.load();
    double seconds = gSampleRate > 0 ? (double)frames / gSampleRate : 0.0;
    size_t avail = gRing.available();
    LOGI("STOPPED: frames=%lld time=%.2fs ringAvail=%zu",
         (long long)frames, seconds, avail);
    char msg[128];
    std::snprintf(msg, sizeof(msg), "STOPPED %.2fs (%lld frames)", seconds, (long long)frames);
    return msg;
}

int readPcm(uint8_t* out, int maxBytes) {
    if (maxBytes <= 0) return 0;
    return (int)gRing.read(out, (size_t)maxBytes);
}

void getLevels(float out[6]) {
    out[0] = gPeakL.exchange(-120.f);
    out[1] = gPeakR.exchange(-120.f);
    out[2] = gRmsL.exchange(-120.f);
    out[3] = gRmsR.exchange(-120.f);
    out[4] = (float)gClipL.exchange(0);
    out[5] = (float)gClipR.exchange(0);
}

int64_t framesProduced() {
    return gFramesProduced.load(std::memory_order_acquire);
}

size_t ringAvailableBytes() {
    return gRing.available();
}

}  // namespace aaudio_cap
