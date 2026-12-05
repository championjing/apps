#include <jni.h>
#include <aaudio/AAudio.h>
#include <android/log.h>

#include <atomic>
#include <cstdint>
#include <cstdio>
#include <cmath>
#include <cstring>
#include <thread>
#include <unistd.h>
#include <vector>

#define TAG "AAudioRec"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

std::atomic<bool> gRunning{false};
std::thread gThread;
FILE* gFile = nullptr;
AAudioStream* gStream = nullptr;

uint64_t gFramesWritten = 0;
int gChannels = 2;
int gSampleRate = 48000;
int gSrcFormat = AAUDIO_FORMAT_PCM_I24_PACKED;

// 电平计量：UI 轮询 exchange 读取（读后重置，天然窗口峰值）
std::atomic<float> gPeakL{-120.f}, gPeakR{-120.f};
std::atomic<float> gRmsL{-120.f}, gRmsR{-120.f};
std::atomic<int> gClipL{0}, gClipR{0};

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
    if (channels < 1) return;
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

// WAV 落盘统一为 24bit packed
void writeWavHeader(FILE* f, int sampleRate, int channels, bool finalize) {
    const uint16_t bitsPerSample = 24;
    const uint16_t blockAlign = (uint16_t)(channels * bitsPerSample / 8);
    const uint32_t byteRate = (uint32_t)(sampleRate * blockAlign);
    const uint32_t dataBytes = finalize
            ? (uint32_t)(gFramesWritten * blockAlign)
            : 0xFFFFFFFFu;
    const uint32_t riffSize = finalize ? 36u + dataBytes : 0xFFFFFFFFu;

    uint8_t h[44];
    memcpy(h + 0, "RIFF", 4);
    memcpy(h + 4, &riffSize, 4);
    memcpy(h + 8, "WAVE", 4);
    memcpy(h + 12, "fmt ", 4);
    const uint32_t fmtSize = 16;
    memcpy(h + 16, &fmtSize, 4);
    const uint16_t fmt = 1; // PCM
    memcpy(h + 20, &fmt, 2);
    const uint16_t ch = (uint16_t)channels;
    memcpy(h + 22, &ch, 2);
    const uint32_t sr = (uint32_t)sampleRate;
    memcpy(h + 24, &sr, 4);
    memcpy(h + 28, &byteRate, 4);
    memcpy(h + 32, &blockAlign, 2);
    memcpy(h + 34, &bitsPerSample, 2);
    memcpy(h + 36, "data", 4);
    memcpy(h + 40, &dataBytes, 4);
    fwrite(h, 1, 44, f);
}

// 把一帧样本转成 24bit packed 写入输出缓冲
int convertFrame(const uint8_t* src, uint8_t* dst, int channels, int srcFormat) {
    if (srcFormat == AAUDIO_FORMAT_PCM_I24_PACKED) {
        memcpy(dst, src, (size_t)channels * 3);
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
    const int framesPerRead = gSampleRate / 100; // 10ms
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
        if (fwrite(dstBuf.data(), 1, total, gFile) != total) {
            LOGE("fwrite failed");
            gRunning.store(false);
            break;
        }
        measure(dstBuf.data(), frames, gChannels);
        gFramesWritten += (uint64_t)frames;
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

} // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_xuanyuan_audiorec_NativeBridge_startRecording(
        JNIEnv* env, jobject, jint fd) {
    if (gFile != nullptr) { // 防重入：已在录音时拒绝，避免覆盖句柄
        ::close((int)fd);
        return env->NewStringUTF("[ERR] already recording");
    }
    gFile = fdopen((int)fd, "wb");
    if (!gFile) {
        ::close((int)fd);
        return env->NewStringUTF("[ERR] fdopen failed");
    }

    AAudioStreamBuilder* builder = nullptr;
    aaudio_result_t res = AAudio_createStreamBuilder(&builder);
    if (res != AAUDIO_OK) {
        fclose(gFile);
        return env->NewStringUTF("[ERR] create builder failed");
    }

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
        fclose(gFile);
        char msg[128];
        snprintf(msg, sizeof(msg), "[ERR] openStream failed: %d", (int)res);
        return env->NewStringUTF(msg);
    }

    gSampleRate = AAudioStream_getSampleRate(gStream);
    gChannels = AAudioStream_getChannelCount(gStream);
    aaudio_sharing_mode_t sharing = AAudioStream_getSharingMode(gStream);
    int32_t deviceId = AAudioStream_getDeviceId(gStream);
    int32_t burst = AAudioStream_getFramesPerBurst(gStream);
    int32_t actualFmt = AAudioStream_getFormat(gStream);
    int32_t bcap = AAudioStream_getBufferCapacityInFrames(gStream);

    LOGI("NEGOTIATED: rate=%d ch=%d fmt=%s sharing=%s device=%d burst=%d cap=%d",
         gSampleRate, gChannels, fmtName(actualFmt),
         sharing == AAUDIO_SHARING_MODE_EXCLUSIVE ? "EXCLUSIVE" : "SHARED",
         deviceId, burst, bcap);

    res = AAudioStream_requestStart(gStream);
    if (res != AAUDIO_OK) {
        LOGE("requestStart failed: %d", (int)res);
        AAudioStream_close(gStream);
        gStream = nullptr;
        fclose(gFile);
        char msg[128];
        snprintf(msg, sizeof(msg), "[ERR] requestStart failed: %d", (int)res);
        return env->NewStringUTF(msg);
    }

    gFramesWritten = 0;
    resetLevels();
    writeWavHeader(gFile, gSampleRate, gChannels, false);

    gRunning.store(true);
    gThread = std::thread(recordLoop);

    char info[256];
    snprintf(info, sizeof(info),
             "OK %dHz %dch %s %s dev=%d",
             gSampleRate, gChannels, fmtName(actualFmt),
             sharing == AAUDIO_SHARING_MODE_EXCLUSIVE ? "EXCLUSIVE" : "SHARED",
             deviceId);
    return env->NewStringUTF(info);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_xuanyuan_audiorec_NativeBridge_stopRecording(JNIEnv* env, jobject) {
    if (gFile == nullptr) {
        return env->NewStringUTF("[WARN] not recording");
    }
    gRunning.store(false);
    if (gThread.joinable()) gThread.join();

    if (gStream) {
        AAudioStream_requestStop(gStream);
        AAudioStream_close(gStream);
        gStream = nullptr;
    }
    if (gFile) {
        fflush(gFile);
        fseek(gFile, 0, SEEK_SET);
        writeWavHeader(gFile, gSampleRate, gChannels, true);
        fclose(gFile);
        gFile = nullptr;
    }

    double seconds = gSampleRate > 0 ? (double)gFramesWritten / gSampleRate : 0.0;
    LOGI("STOPPED: frames=%llu time=%.2fs", (unsigned long long)gFramesWritten, seconds);
    char info[128];
    snprintf(info, sizeof(info), "STOPPED %.2fs (%llu frames)",
             seconds, (unsigned long long)gFramesWritten);
    return env->NewStringUTF(info);
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_xuanyuan_audiorec_NativeBridge_getLevels(JNIEnv* env, jobject) {
    // 读后重置：UI 每次轮询取走窗口内的峰值/最大 RMS/clip 计数
    float v[6] = {
            gPeakL.exchange(-120.f), gPeakR.exchange(-120.f),
            gRmsL.exchange(-120.f), gRmsR.exchange(-120.f),
            (float)gClipL.exchange(0), (float)gClipR.exchange(0)
    };
    jfloatArray arr = env->NewFloatArray(6);
    if (arr != nullptr) env->SetFloatArrayRegion(arr, 0, 6, v);
    return arr;
}
