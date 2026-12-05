/* SPDX-License-Identifier: Apache-2.0 */
/* Copyright 2026 OpenCineCam contributors */

// JNI surface of the lossless MOV remuxer, bound by
// com.librestatic.opencinecam.media.video.MovAudioMuxerNative.
//
// The Kotlin side reads an existing HEVC video track through MediaExtractor and a
// 24-bit WAV sidecar through its RIFF header, then feeds both here: the video
// access units are copied untouched (length-prefixed NALs) and the PCM is written
// as QuickTime 'in24' big-endian samples. The result is a MOV whose video track is
// the original encoded stream and whose audio is lossless PCM — the xiaomi15U-V
// reference layout, without re-encoding either track.

#include <jni.h>
#include <unistd.h>

#include <cstdint>
#include <vector>

#include "mov_muxer.h"
#include "nal_parse.h"

namespace {

xuanyuan::MovWriter* writer_of(jlong handle) {
    return reinterpret_cast<xuanyuan::MovWriter*>(handle);
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_librestatic_opencinecam_media_video_MovAudioMuxerNative_nativeOpen(
        JNIEnv* env, jclass, jint fd, jbyteArray hvcC, jint width, jint height,
        jint rotation_deg, jint audio_rate, jint audio_channels) {
    if (fd < 0 || hvcC == nullptr || width <= 0 || height <= 0 || audio_rate <= 0 ||
            audio_channels <= 0) {
        return 0;
    }
    const jsize len = env->GetArrayLength(hvcC);
    if (len <= 0) return 0;
    std::vector<uint8_t> config(static_cast<size_t>(len));
    env->GetByteArrayRegion(hvcC, 0, len, reinterpret_cast<jbyte*>(config.data()));
    if (env->ExceptionCheck()) return 0;

    // Own a duplicate: the caller keeps (and closes) its ParcelFileDescriptor.
    const int owned = ::dup(fd);
    if (owned < 0) return 0;
    auto* writer = new xuanyuan::MovWriter();
    xuanyuan::HvcCConfig hvc;
    hvc.data = config;
    hvc.width = static_cast<uint32_t>(width);
    hvc.height = static_cast<uint32_t>(height);
    hvc.rotationDeg = rotation_deg;
    if (!writer->open(owned, hvc, static_cast<uint32_t>(audio_rate),
                      static_cast<uint8_t>(audio_channels))) {
        ::close(owned);
        delete writer;
        return 0;
    }
    return reinterpret_cast<jlong>(writer);
}

JNIEXPORT jboolean JNICALL
Java_com_librestatic_opencinecam_media_video_MovAudioMuxerNative_nativeWriteVideo(
        JNIEnv* env, jclass, jlong handle, jbyteArray sample, jlong cts_us, jboolean keyframe) {
    auto* writer = writer_of(handle);
    if (writer == nullptr || sample == nullptr) return JNI_FALSE;
    const jsize len = env->GetArrayLength(sample);
    if (len <= 0) return JNI_FALSE;
    std::vector<uint8_t> bytes(static_cast<size_t>(len));
    env->GetByteArrayRegion(sample, 0, len, reinterpret_cast<jbyte*>(bytes.data()));
    if (env->ExceptionCheck()) return JNI_FALSE;
    writer->writeVideoLengthPrefixed(bytes.data(), bytes.size(), static_cast<int64_t>(cts_us),
                                     keyframe == JNI_TRUE);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_librestatic_opencinecam_media_video_MovAudioMuxerNative_nativeWriteAudio(
        JNIEnv* env, jclass, jlong handle, jbyteArray pcm, jint frames) {
    auto* writer = writer_of(handle);
    if (writer == nullptr || pcm == nullptr || frames <= 0) return JNI_FALSE;
    const jsize len = env->GetArrayLength(pcm);
    if (len <= 0) return JNI_FALSE;
    std::vector<uint8_t> bytes(static_cast<size_t>(len));
    env->GetByteArrayRegion(pcm, 0, len, reinterpret_cast<jbyte*>(bytes.data()));
    if (env->ExceptionCheck()) return JNI_FALSE;
    writer->writeAudioPcm24Le(bytes.data(), static_cast<size_t>(frames));
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_librestatic_opencinecam_media_video_MovAudioMuxerNative_nativeClose(
        JNIEnv*, jclass, jlong handle) {
    auto* writer = writer_of(handle);
    if (writer == nullptr) return JNI_FALSE;
    const bool ok = writer->close();
    delete writer;
    return ok ? JNI_TRUE : JNI_FALSE;
}

// Builds an HEVCDecoderConfigurationRecord from Annex-B VPS/SPS/PPS payloads.
JNIEXPORT jbyteArray JNICALL
Java_com_librestatic_opencinecam_media_video_MovAudioMuxerNative_nativeBuildHvcC(
        JNIEnv* env, jclass, jbyteArray vps, jbyteArray sps, jbyteArray pps) {
    if (vps == nullptr || sps == nullptr || pps == nullptr) return nullptr;
    const auto copy = [env](jbyteArray array) {
        const jsize len = env->GetArrayLength(array);
        std::vector<uint8_t> out(static_cast<size_t>(len));
        if (len > 0) env->GetByteArrayRegion(array, 0, len, reinterpret_cast<jbyte*>(out.data()));
        return out;
    };
    const std::vector<uint8_t> v = copy(vps);
    const std::vector<uint8_t> s = copy(sps);
    const std::vector<uint8_t> p = copy(pps);
    if (env->ExceptionCheck()) return nullptr;
    const std::vector<uint8_t> config = xuanyuan::buildHvcC(
            v.data(), v.size(), s.data(), s.size(), p.data(), p.size());
    jbyteArray out = env->NewByteArray(static_cast<jsize>(config.size()));
    if (out == nullptr) return nullptr;
    env->SetByteArrayRegion(out, 0, static_cast<jsize>(config.size()),
                            reinterpret_cast<const jbyte*>(config.data()));
    return out;
}

}  // extern "C"
