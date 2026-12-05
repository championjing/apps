/* SPDX-License-Identifier: Apache-2.0 */
/* Copyright 2026 OpenCineCam contributors */

// JNI surface of the 24-bit AAudio capture, bound by
// com.librestatic.opencinecam.media.audio.AAudio24Native
// (docs/plans/2026-11-30-audio-pipeline-migration.md §3.1, ported from
// xiaomi15U-V where the path was verified on the Mi 15 Ultra).
//
// One native read thread moves frames from an EXCLUSIVE, low-latency,
// UNPROCESSED AAudio input stream into a 4 MiB SPSC ring the feeder drains
// through nativeRead; the ring holds ~14.5 s of 48 kHz stereo S24, so a write
// stall does not drop audio. The negotiation chain is I24_PACKED -> FLOAT ->
// I16 (ADR-0038): the first two land in the ring as S24_LE — I24 byte-exact,
// float through one fixed, deterministic rounding — and I16 keeps its
// untouched S16_LE bytes; a 16-bit source is never widened to impersonate
// 24-bit.
//
// The handle is a pointer to a Capture24 instance; every entry point accepts
// 0 and does nothing with it. AAudioPcmInput-style Kotlin wrappers serialise
// close against the other calls.
//
// The timestamp is CLOCK_BOOTTIME (the CaptureEpochClock contract, like
// AudioRecord's TIMEBASE_BOOTTIME), monotonically checked: a failed or
// regressed sample is swallowed and the last valid one served, and only
// kTimestampFaultLimit faults in a row switch the caller to its own
// frame-count estimate (reported through nativeTimestampFallback).

#include <aaudio/AAudio.h>
#include <android/log.h>
#include <jni.h>
#include <time.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <thread>
#include <vector>

#include "ringbuf.h"

namespace {

constexpr const char* kTag = "OccAAudio24";

// The ring: 4 MiB (a power of two), ~14.5 s of 48 kHz stereo 24-bit.
constexpr size_t kRingBytes = 4 * 1024 * 1024;

// Consecutive timestamp faults before the caller falls back to frame counting.
constexpr int kTimestampFaultLimit = 5;

// A blocking stream read gives up after this long (the read loop re-polls).
constexpr int64_t kReadTimeoutNs = 500'000'000;

// Indices of the int[] nativeDescribe fills; AAudio24Native mirrors them.
constexpr int kInfo24Rate = 0;
constexpr int kInfo24Channels = 1;
constexpr int kInfo24SrcFormat = 2;
constexpr int kInfo24RingBytesPerSample = 3;
constexpr int kInfo24DeviceId = 4;
constexpr int kInfo24SharingMode = 5;
constexpr int kInfo24PerformanceMode = 6;
constexpr int kInfo24FramesPerBurst = 7;
constexpr int kInfo24SessionId = 8;
constexpr int kInfo24BufferCapacity = 9;
constexpr int kInfo24Count = 10;

// Indices of the float[6] nativeGetLevels fills: peak, RMS and clip count per
// channel, dBFS for the first two; every value is read-and-reset.
constexpr int kLevelPeakL = 0;
constexpr int kLevelPeakR = 1;
constexpr int kLevelRmsL = 2;
constexpr int kLevelRmsR = 3;
constexpr int kLevelClipL = 4;
constexpr int kLevelClipR = 5;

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

inline int srcBytesPerSample(int fmt) {
    if (fmt == AAUDIO_FORMAT_PCM_FLOAT) return 4;
    if (fmt == AAUDIO_FORMAT_PCM_I24_PACKED) return 3;
    return 2;
}

class Capture24 {
public:
    // Opens a stream through the format negotiation chain, or returns nullptr
    // with the aaudio_result_t of the last failure in *result.
    static Capture24* open(int sample_rate, int channels, int device_id, int input_preset,
                           aaudio_result_t* result) {
        AAudioStreamBuilder* builder = nullptr;
        aaudio_result_t status = AAudio_createStreamBuilder(&builder);
        if (status != AAUDIO_OK || builder == nullptr) {
            *result = status != AAUDIO_OK ? status : AAUDIO_ERROR_INTERNAL;
            return nullptr;
        }
        AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_INPUT);
        AAudioStreamBuilder_setSampleRate(builder, sample_rate);
        AAudioStreamBuilder_setChannelCount(builder, channels);
        AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_EXCLUSIVE);
        AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
        AAudioStreamBuilder_setInputPreset(builder, input_preset);
        if (device_id != 0) AAudioStreamBuilder_setDeviceId(builder, device_id);
        // AAudio may open a stream in a format other than the one asked for; the
        // chain therefore reads the format back and refuses what it cannot carry
        // (only I24_PACKED, FLOAT and I16 are the passthrough grades).
        static const int kChain[] = {
                AAUDIO_FORMAT_PCM_I24_PACKED,
                AAUDIO_FORMAT_PCM_FLOAT,
                AAUDIO_FORMAT_PCM_I16,
        };
        AAudioStream* stream = nullptr;
        for (int fmt : kChain) {
            AAudioStreamBuilder_setFormat(builder, fmt);
            status = AAudioStreamBuilder_openStream(builder, &stream);
            __android_log_print(status == AAUDIO_OK ? ANDROID_LOG_INFO : ANDROID_LOG_DEBUG, kTag,
                                "openStream: asked %d, result %d", fmt, (int)status);
            if (status == AAUDIO_OK && stream != nullptr) break;
            stream = nullptr;
        }
        AAudioStreamBuilder_delete(builder);
        if (status != AAUDIO_OK || stream == nullptr) {
            *result = status != AAUDIO_OK ? status : AAUDIO_ERROR_INTERNAL;
            return nullptr;
        }
        const int actual = AAudioStream_getFormat(stream);
        if (actual != AAUDIO_FORMAT_PCM_I24_PACKED && actual != AAUDIO_FORMAT_PCM_FLOAT &&
                actual != AAUDIO_FORMAT_PCM_I16) {
            AAudioStream_close(stream);
            *result = AAUDIO_ERROR_INVALID_FORMAT;
            return nullptr;
        }
        return new Capture24(stream, actual);
    }

    int sampleRate() const { return sample_rate_; }
    int channels() const { return channels_; }
    int srcFormat() const { return src_format_; }
    int ringBytesPerSample() const { return frame_bytes_ / channels_; }

    bool describe(jint* out) {
        if (stream_ == nullptr) return false;
        out[kInfo24Rate] = AAudioStream_getSampleRate(stream_);
        out[kInfo24Channels] = AAudioStream_getChannelCount(stream_);
        out[kInfo24SrcFormat] = AAudioStream_getFormat(stream_);
        out[kInfo24RingBytesPerSample] = ringBytesPerSample();
        out[kInfo24DeviceId] = AAudioStream_getDeviceId(stream_);
        out[kInfo24SharingMode] = AAudioStream_getSharingMode(stream_);
        out[kInfo24PerformanceMode] = AAudioStream_getPerformanceMode(stream_);
        out[kInfo24FramesPerBurst] = AAudioStream_getFramesPerBurst(stream_);
        out[kInfo24SessionId] = AAudioStream_getSessionId(stream_);
        out[kInfo24BufferCapacity] = AAudioStream_getBufferCapacityInFrames(stream_);
        return true;
    }

    aaudio_result_t start() {
        if (stream_ == nullptr) return AAUDIO_ERROR_NULL;
        std::lock_guard<std::mutex> lock(lifecycle_);
        aaudio_result_t status = AAudioStream_requestStart(stream_);
        if (status != AAUDIO_OK) return status;
        ring_.reset();
        frames_produced_.store(0);
        read_error_.store(AAUDIO_OK);
        fault_count_.store(0);
        timestamp_fallback_.store(false);
        last_position_.store(kNoPosition);
        running_.store(true);
        thread_ = std::thread([this] { readLoop(); });
        return AAUDIO_OK;
    }

    aaudio_result_t stop() {
        std::lock_guard<std::mutex> lock(lifecycle_);
        running_.store(false);
        aaudio_result_t status = stream_ != nullptr ? AAudioStream_requestStop(stream_) : AAUDIO_ERROR_NULL;
        if (thread_.joinable()) thread_.join();
        {
            std::lock_guard<std::mutex> data_lock(data_mutex_);
            data_ready_.notify_all();
        }
        return status;
    }

    // Reads up to byte_count bytes (whole frames) into dst, waiting for data up
    // to timeout_ns. Returns the bytes read, 0 on a timeout with nothing there,
    // or the read thread's fatal aaudio_result_t once the ring is drained.
    int read(uint8_t* dst, int byte_count, int64_t timeout_ns) {
        if (byte_count <= 0 || dst == nullptr) return AAUDIO_ERROR_ILLEGAL_ARGUMENT;
        {
            std::unique_lock<std::mutex> lock(data_mutex_);
            const auto deadline = std::chrono::steady_clock::now() +
                    std::chrono::nanoseconds(timeout_ns);
            while (ring_.available() < static_cast<size_t>(byte_count) && running_.load() &&
                    read_error_.load() == AAUDIO_OK) {
                if (data_ready_.wait_until(lock, deadline) == std::cv_status::timeout) break;
            }
        }
        size_t available = ring_.available();
        if (available == 0) {
            const aaudio_result_t error = read_error_.load();
            if (error != AAUDIO_OK) return error;
            return 0;
        }
        size_t bytes = std::min(static_cast<size_t>(byte_count), available);
        bytes -= bytes % static_cast<size_t>(frame_bytes_);
        return static_cast<int>(ring_.read(dst, bytes));
    }

    // Serves the monotonic CLOCK_BOOTTIME capture position, or false once the
    // faults pile up (the caller then counts frames itself).
    bool timestamp(int64_t* position, int64_t* nanos) {
        if (stream_ == nullptr) return false;
        int64_t frame_position = 0;
        int64_t time_ns = 0;
        const aaudio_result_t status =
                AAudioStream_getTimestamp(stream_, CLOCK_BOOTTIME, &frame_position, &time_ns);
        const int64_t last = last_position_.load();
        if (status == AAUDIO_OK && (last == kNoPosition || frame_position >= last)) {
            last_position_.store(frame_position);
            last_time_ns_.store(time_ns);
            fault_count_.store(0);
            *position = frame_position;
            *nanos = time_ns;
            return true;
        }
        // A single failed or regressed sample is swallowed; the last valid one is
        // served so a glitch cannot kill the take.
        if (fault_count_.fetch_add(1) + 1 >= kTimestampFaultLimit) {
            timestamp_fallback_.store(true);
            return false;
        }
        if (last == kNoPosition) return false;
        *position = last;
        *nanos = last_time_ns_.load();
        return true;
    }

    void levels(float out[6]) {
        out[kLevelPeakL] = peak_l_.exchange(-120.f);
        out[kLevelPeakR] = peak_r_.exchange(-120.f);
        out[kLevelRmsL] = rms_l_.exchange(-120.f);
        out[kLevelRmsR] = rms_r_.exchange(-120.f);
        out[kLevelClipL] = static_cast<float>(clips_l_.exchange(0));
        out[kLevelClipR] = static_cast<float>(clips_r_.exchange(0));
    }

    int overruns() const { return overruns_.load(); }
    int64_t framesProduced() const { return frames_produced_.load(); }
    bool timestampFallback() const { return timestamp_fallback_.load(); }

    // Stops the read thread, frees the stream and the instance. The handle is
    // dead afterwards; the caller forgets it.
    void closeAndDelete() {
        {
            std::lock_guard<std::mutex> lock(lifecycle_);
            running_.store(false);
            if (thread_.joinable()) thread_.join();
            if (stream_ != nullptr) {
                AAudioStream_requestStop(stream_);
                AAudioStream_close(stream_);
                stream_ = nullptr;
            }
        }
        delete this;
    }

private:
    static constexpr int64_t kNoPosition = -1;

    Capture24(AAudioStream* stream, int src_format)
        : stream_(stream),
          src_format_(src_format),
          ring_(kRingBytes),
          sample_rate_(AAudioStream_getSampleRate(stream)),
          channels_(AAudioStream_getChannelCount(stream)),
          frame_bytes_(channels_ * (src_format == AAUDIO_FORMAT_PCM_I16 ? 2 : 3)) {}

    void readLoop() {
        const int frames_per_read = sample_rate_ / 100;  // 10 ms
        const int src_frame_bytes = channels_ * srcBytesPerSample(src_format_);
        std::vector<uint8_t> src(static_cast<size_t>(frames_per_read) * src_frame_bytes);
        std::vector<uint8_t> dst(static_cast<size_t>(frames_per_read) * frame_bytes_);
        while (running_.load()) {
            const aaudio_result_t frames = AAudioStream_read(
                    stream_, src.data(), frames_per_read, kReadTimeoutNs);
            if (frames < 0) {
                // The stream is gone (pulled device, dead server): serve the ring's
                // remainder, then surface the error from read.
                read_error_.store(frames);
                running_.store(false);
                {
                    std::lock_guard<std::mutex> lock(data_mutex_);
                    data_ready_.notify_all();
                }
                __android_log_print(ANDROID_LOG_ERROR, kTag, "Read failed: %d", (int)frames);
                return;
            }
            if (frames == 0) continue;
            const size_t total = static_cast<size_t>(frames) * static_cast<size_t>(frame_bytes_);
            if (src_format_ == AAUDIO_FORMAT_PCM_FLOAT) {
                // The one permitted mathematical operation of the float-converted
                // grade: clamp to [-1, 1] and scale to S24_LE, a fixed truncation
                // that the byte-level tests pin down.
                const float* in = reinterpret_cast<const float*>(src.data());
                uint8_t* out = dst.data();
                for (size_t i = 0; i < static_cast<size_t>(frames) * channels_; i++) {
                    float s = in[i];
                    if (s > 1.f) s = 1.f;
                    if (s < -1.f) s = -1.f;
                    const int32_t v = static_cast<int32_t>(s * 8388607.f);
                    out[i * 3 + 0] = static_cast<uint8_t>(v & 0xFF);
                    out[i * 3 + 1] = static_cast<uint8_t>((v >> 8) & 0xFF);
                    out[i * 3 + 2] = static_cast<uint8_t>((v >> 16) & 0xFF);
                }
            } else {
                // I24_PACKED and I16 pass through byte-exact.
                std::memcpy(dst.data(), src.data(), total);
            }
            if (ring_.write(dst.data(), total) != total) {
                overruns_.fetch_add(1);
                __android_log_print(ANDROID_LOG_ERROR, kTag,
                                    "Ring overflow: the feeder fell behind; audio was dropped.");
            }
            measure(dst.data(), static_cast<int64_t>(frames));
            frames_produced_.fetch_add(frames);
            {
                // Under the mutex: a reader between its condition check and its wait
                // cannot miss this notification.
                std::lock_guard<std::mutex> lock(data_mutex_);
                data_ready_.notify_all();
            }
        }
    }

    // Window peak/RMS merged as running maxima (read-and-reset through levels),
    // plus clip counts at the format's full scale.
    void measure(const uint8_t* p, int64_t frames) {
        const int bytes_per_sample = frame_bytes_ / channels_;
        const float full = bytes_per_sample == 3 ? 8388608.f : 32768.f;
        const int32_t clip_threshold = bytes_per_sample == 3 ? 8388607 : 32767;
        const int right = channels_ > 1 ? 1 : 0;
        double sum_l = 0, sum_r = 0;
        int32_t peak_l = 0, peak_r = 0;
        for (int64_t i = 0; i < frames; i++) {
            const uint8_t* frame = p + static_cast<size_t>(i) * frame_bytes_;
            int32_t l, r;
            if (bytes_per_sample == 3) {
                l = s24(frame);
                r = s24(frame + right * 3);
            } else {
                l = static_cast<int16_t>(frame[0] | (frame[1] << 8));
                r = static_cast<int16_t>(frame[right * 2] | (frame[right * 2 + 1] << 8));
            }
            const int32_t al = l < 0 ? -l : l;
            const int32_t ar = r < 0 ? -r : r;
            if (al > peak_l) peak_l = al;
            if (ar > peak_r) peak_r = ar;
            if (al >= clip_threshold) clips_l_.fetch_add(1);
            if (ar >= clip_threshold) clips_r_.fetch_add(1);
            sum_l += static_cast<double>(l) * l;
            sum_r += static_cast<double>(r) * r;
        }
        mergeLevel(&peak_l_, toDb(static_cast<float>(peak_l) / full));
        mergeLevel(&peak_r_, toDb(static_cast<float>(peak_r) / full));
        mergeLevel(&rms_l_, toDb(sqrtf(static_cast<float>(sum_l / frames)) / full));
        mergeLevel(&rms_r_, toDb(sqrtf(static_cast<float>(sum_r / frames)) / full));
    }

    static void mergeLevel(std::atomic<float>* slot, float value) {
        float previous = slot->load();
        while (value > previous && !slot->compare_exchange_weak(previous, value)) {}
    }

    std::mutex lifecycle_;
    std::mutex data_mutex_;
    std::condition_variable data_ready_;
    std::thread thread_;
    AAudioStream* stream_;
    int src_format_;
    RingBuffer ring_;
    int sample_rate_;
    int channels_;
    int frame_bytes_;
    std::atomic<bool> running_{false};
    std::atomic<aaudio_result_t> read_error_{AAUDIO_OK};
    std::atomic<int64_t> frames_produced_{0};
    std::atomic<int> overruns_{0};
    std::atomic<int> fault_count_{0};
    std::atomic<bool> timestamp_fallback_{false};
    std::atomic<int64_t> last_position_{kNoPosition};
    std::atomic<int64_t> last_time_ns_{0};
    std::atomic<float> peak_l_{-120.f};
    std::atomic<float> peak_r_{-120.f};
    std::atomic<float> rms_l_{-120.f};
    std::atomic<float> rms_r_{-120.f};
    std::atomic<int> clips_l_{0};
    std::atomic<int> clips_r_{0};
};

Capture24* capture_of(jlong handle) { return reinterpret_cast<Capture24*>(handle); }

void put_result(JNIEnv* env, jintArray out, aaudio_result_t result) {
    if (out == nullptr || env->GetArrayLength(out) < 1) return;
    const jint value = result;
    env->SetIntArrayRegion(out, 0, 1, &value);
}

}  // namespace

extern "C" {

// Opens the 24-bit capture through the negotiation chain. Returns the handle,
// or 0 with the last aaudio_result_t in result[0].
JNIEXPORT jlong JNICALL
Java_com_librestatic_opencinecam_media_audio_AAudio24Native_nativeOpen(
        JNIEnv* env, jclass, jint sample_rate, jint channels, jint device_id, jint input_preset,
        jintArray result) {
    if (sample_rate <= 0 || channels <= 0) {
        put_result(env, result, AAUDIO_ERROR_ILLEGAL_ARGUMENT);
        return 0;
    }
    aaudio_result_t status = AAUDIO_OK;
    Capture24* capture = Capture24::open(sample_rate, channels, device_id, input_preset, &status);
    if (capture == nullptr) {
        put_result(env, result, status != AAUDIO_OK ? status : AAUDIO_ERROR_INTERNAL);
        return 0;
    }
    put_result(env, result, AAUDIO_OK);
    return reinterpret_cast<jlong>(capture);
}

// Fills out (kInfo24Count ints, the indices above) with what the stream and the
// ring actually opened as. False for a 0 handle.
JNIEXPORT jboolean JNICALL
Java_com_librestatic_opencinecam_media_audio_AAudio24Native_nativeDescribe(
        JNIEnv* env, jclass, jlong handle, jintArray out) {
    Capture24* capture = capture_of(handle);
    if (capture == nullptr || out == nullptr || env->GetArrayLength(out) < kInfo24Count) {
        return JNI_FALSE;
    }
    jint info[kInfo24Count];
    if (!capture->describe(info)) return JNI_FALSE;
    env->SetIntArrayRegion(out, 0, kInfo24Count, info);
    return JNI_TRUE;
}

// Starts the stream and its read thread.
JNIEXPORT jint JNICALL
Java_com_librestatic_opencinecam_media_audio_AAudio24Native_nativeStart(
        JNIEnv*, jclass, jlong handle) {
    Capture24* capture = capture_of(handle);
    return capture == nullptr ? AAUDIO_ERROR_NULL : capture->start();
}

// Reads up to byte_count bytes into the direct buffer, waiting up to
// timeout_nanos. Returns the bytes read, 0 on a timeout, or a negative
// aaudio_result_t once the stream has failed and the ring is drained.
JNIEXPORT jint JNICALL
Java_com_librestatic_opencinecam_media_audio_AAudio24Native_nativeRead(
        JNIEnv* env, jclass, jlong handle, jobject buffer, jint byte_count, jlong timeout_nanos) {
    Capture24* capture = capture_of(handle);
    if (capture == nullptr) return AAUDIO_ERROR_NULL;
    if (buffer == nullptr || byte_count <= 0 || timeout_nanos < 0) {
        return AAUDIO_ERROR_ILLEGAL_ARGUMENT;
    }
    uint8_t* base = static_cast<uint8_t*>(env->GetDirectBufferAddress(buffer));
    const jlong capacity = env->GetDirectBufferCapacity(buffer);
    if (base == nullptr || capacity < byte_count) return AAUDIO_ERROR_ILLEGAL_ARGUMENT;
    return capture->read(base, byte_count, timeout_nanos);
}

// out[0] = frame position, out[1] = CLOCK_BOOTTIME nanoseconds. False until a
// position is published, and once the fault limit switches the caller to
// counting frames itself.
JNIEXPORT jboolean JNICALL
Java_com_librestatic_opencinecam_media_audio_AAudio24Native_nativeGetTimestamp(
        JNIEnv* env, jclass, jlong handle, jlongArray out) {
    Capture24* capture = capture_of(handle);
    if (capture == nullptr || out == nullptr || env->GetArrayLength(out) < 2) return JNI_FALSE;
    int64_t position = 0;
    int64_t nanos = 0;
    if (!capture->timestamp(&position, &nanos)) return JNI_FALSE;
    const jlong values[2] = {static_cast<jlong>(position), static_cast<jlong>(nanos)};
    env->SetLongArrayRegion(out, 0, 2, values);
    return JNI_TRUE;
}

// Peak/RMS (dBFS) and clip counts per channel, read-and-reset.
JNIEXPORT void JNICALL
Java_com_librestatic_opencinecam_media_audio_AAudio24Native_nativeGetLevels(
        JNIEnv* env, jclass, jlong handle, jfloatArray out) {
    Capture24* capture = capture_of(handle);
    if (capture == nullptr || out == nullptr || env->GetArrayLength(out) < 6) return;
    float levels[6];
    capture->levels(levels);
    env->SetFloatArrayRegion(out, 0, 6, levels);
}

// Ring overruns: the feeder fell behind and audio was dropped.
JNIEXPORT jint JNICALL
Java_com_librestatic_opencinecam_media_audio_AAudio24Native_nativeOverrunCount(
        JNIEnv*, jclass, jlong handle) {
    Capture24* capture = capture_of(handle);
    return capture == nullptr ? 0 : capture->overruns();
}

// The frames the read thread moved into the ring since the start; the caller
// estimates the capture position from it once the timestamp faults.
JNIEXPORT jlong JNICALL
Java_com_librestatic_opencinecam_media_audio_AAudio24Native_nativeFramesProduced(
        JNIEnv*, jclass, jlong handle) {
    Capture24* capture = capture_of(handle);
    return capture == nullptr ? 0 : capture->framesProduced();
}

// True once consecutive timestamp faults switched the caller to frame counting.
JNIEXPORT jboolean JNICALL
Java_com_librestatic_opencinecam_media_audio_AAudio24Native_nativeTimestampFallback(
        JNIEnv*, jclass, jlong handle) {
    Capture24* capture = capture_of(handle);
    return capture != nullptr && capture->timestampFallback();
}

JNIEXPORT jint JNICALL
Java_com_librestatic_opencinecam_media_audio_AAudio24Native_nativeStop(
        JNIEnv*, jclass, jlong handle) {
    Capture24* capture = capture_of(handle);
    return capture == nullptr ? AAUDIO_ERROR_NULL : capture->stop();
}

// Frees the stream and the instance; the handle is dead afterwards.
JNIEXPORT void JNICALL
Java_com_librestatic_opencinecam_media_audio_AAudio24Native_nativeClose(
        JNIEnv*, jclass, jlong handle) {
    Capture24* capture = capture_of(handle);
    if (capture == nullptr) return;
    capture->closeAndDelete();
}

JNIEXPORT jstring JNICALL
Java_com_librestatic_opencinecam_media_audio_AAudio24Native_nativeResultText(
        JNIEnv* env, jclass, jint result) {
    const char* text = AAudio_convertResultToText(result);
    return env->NewStringUTF(text != nullptr ? text : "");
}

}  // extern "C"
