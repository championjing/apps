// JNI 桥：Kotlin NativeBridge ↔ 原生层（AAudio 采集 + MOV muxer）。
#include <jni.h>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <vector>

#include "aaudio_capture.h"
#include "mov_muxer.h"
#include "nal_parse.h"

// ---------- 音频 ----------

extern "C" JNIEXPORT jstring JNICALL
Java_com_xuanyuan_xiaomi15u_NativeBridge_startAudio(JNIEnv* env, jobject) {
    return env->NewStringUTF(aaudio_cap::start().c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_xuanyuan_xiaomi15u_NativeBridge_stopAudio(JNIEnv* env, jobject) {
    return env->NewStringUTF(aaudio_cap::stop().c_str());
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_xuanyuan_xiaomi15u_NativeBridge_getAudioLevels(JNIEnv* env, jobject) {
    float v[6];
    aaudio_cap::getLevels(v);
    jfloatArray arr = env->NewFloatArray(6);
    if (arr != nullptr) env->SetFloatArrayRegion(arr, 0, 6, v);
    return arr;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_xuanyuan_xiaomi15u_NativeBridge_readAudioPcm(JNIEnv* env, jobject, jbyteArray buf) {
    jsize cap = env->GetArrayLength(buf);
    if (cap <= 0) return 0;
    jbyte* dst = env->GetByteArrayElements(buf, nullptr);
    int n = aaudio_cap::readPcm(reinterpret_cast<uint8_t*>(dst), (int)cap);
    env->ReleaseByteArrayElements(buf, dst, n > 0 ? 0 : JNI_ABORT);
    return n;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_xuanyuan_xiaomi15u_NativeBridge_getAudioFramesProduced(JNIEnv*, jobject) {
    return (jlong)aaudio_cap::framesProduced();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_xuanyuan_xiaomi15u_NativeBridge_getRingAvailableBytes(JNIEnv*, jobject) {
    return (jint)aaudio_cap::ringAvailableBytes();
}

// ---------- MOV muxer ----------
// 单录制实例：全局 MovWriter，写线程串行调用，start/stop 由服务线程触发。

static std::mutex gMovMutex;
static std::unique_ptr<xuanyuan::MovWriter> gMov;

static std::vector<uint8_t> copyBytes(JNIEnv* env, jbyteArray arr) {
    jsize n = env->GetArrayLength(arr);
    std::vector<uint8_t> v;
    if (n > 0) {
        v.resize((size_t)n);
        jbyte* p = env->GetByteArrayElements(arr, nullptr);
        std::memcpy(v.data(), p, (size_t)n);
        env->ReleaseByteArrayElements(arr, p, JNI_ABORT);
    }
    return v;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_xuanyuan_xiaomi15u_NativeBridge_movOpen(JNIEnv* env, jobject, jint fd,
                                                 jbyteArray vps, jbyteArray sps, jbyteArray pps,
                                                 jint width, jint height, jint rotationDeg) {
    auto v = copyBytes(env, vps);
    auto s = copyBytes(env, sps);
    auto p = copyBytes(env, pps);
    if (v.empty() || s.empty() || p.empty()) return JNI_FALSE;

    xuanyuan::HvcCConfig cfg;
    cfg.width = (uint32_t)width;
    cfg.height = (uint32_t)height;
    cfg.rotationDeg = (int)rotationDeg;   // 视频轨 tkhd 旋转角度，录制开始时锁定
    cfg.data = xuanyuan::buildHvcC(v.data(), v.size(), s.data(), s.size(), p.data(), p.size());
    if (cfg.data.empty()) return JNI_FALSE;

    std::lock_guard<std::mutex> lk(gMovMutex);
    gMov = std::make_unique<xuanyuan::MovWriter>();
    if (!gMov->open((int)fd, cfg, 48000, 2)) {
        gMov.reset();
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_xuanyuan_xiaomi15u_NativeBridge_movWriteVideoSample(JNIEnv* env, jobject,
                                                             jbyteArray data, jlong ctsUs,
                                                             jboolean isKey) {
    jsize n = env->GetArrayLength(data);
    if (n <= 0) return;
    std::vector<uint8_t> buf((size_t)n);
    env->GetByteArrayRegion(data, 0, n, reinterpret_cast<jbyte*>(buf.data()));
    auto refs = xuanyuan::splitNalus(buf.data(), buf.size());
    std::vector<std::vector<uint8_t>> nalus;
    nalus.reserve(refs.size());
    for (auto& r : refs) nalus.emplace_back(r.data, r.data + r.size);
    std::lock_guard<std::mutex> lk(gMovMutex);
    if (gMov) gMov->writeVideo(nalus, (int64_t)ctsUs, isKey == JNI_TRUE);
}

extern "C" JNIEXPORT void JNICALL
Java_com_xuanyuan_xiaomi15u_NativeBridge_movWriteAudioSample(JNIEnv* env, jobject,
                                                             jbyteArray data, jint frames) {
    jsize n = env->GetArrayLength(data);
    if (n <= 0 || frames <= 0) return;
    jbyte* p = env->GetByteArrayElements(data, nullptr);
    std::lock_guard<std::mutex> lk(gMovMutex);
    if (gMov) gMov->writeAudioPcm24Le(reinterpret_cast<uint8_t*>(p), (size_t)frames);
    env->ReleaseByteArrayElements(data, p, JNI_ABORT);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_xuanyuan_xiaomi15u_NativeBridge_movClose(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lk(gMovMutex);
    if (!gMov) return JNI_FALSE;
    bool ok = gMov->close();
    gMov.reset();
    return ok ? JNI_TRUE : JNI_FALSE;
}
