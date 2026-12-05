/* SPDX-License-Identifier: Apache-2.0 */
/* Copyright 2026 OpenCineCam contributors */

package com.librestatic.opencinecam.media.video

/**
 * The JNI surface of `libocc_mov.so`, the lossless MOV remuxer ported from xiaomi15U-V
 * (`media/src/main/cpp/occ_mov_jni.cpp`). It copies an encoded HEVC access unit untouched and
 * writes 24-bit little-endian PCM as QuickTime `in24` big-endian samples. Host JVM tests and
 * Robolectric have no such library, so [isAvailable] is false there and nothing below may be
 * called.
 */
internal object MovAudioMuxerNative {
    val isAvailable: Boolean by lazy {
        try {
            System.loadLibrary("occ_mov")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    /** Opens the writer on a duplicate of [fd] and returns its handle, or 0. */
    @Suppress("LongParameterList")
    @JvmStatic external fun nativeOpen(
        fd: Int,
        hvcC: ByteArray,
        width: Int,
        height: Int,
        rotationDeg: Int,
        audioSampleRate: Int,
        audioChannels: Int,
    ): Long

    /** Writes one access unit already framed as 4-byte big-endian length-prefixed NALs. */
    @JvmStatic external fun nativeWriteVideo(handle: Long, sample: ByteArray, ctsUs: Long, keyframe: Boolean): Boolean

    /** Writes [frames] interleaved 24-bit little-endian PCM frames. */
    @JvmStatic external fun nativeWriteAudio(handle: Long, pcm: ByteArray, frames: Int): Boolean

    /** Flushes the trailing audio chunk, writes `moov`, frees the writer; true on success. */
    @JvmStatic external fun nativeClose(handle: Long): Boolean

    /** Builds an HEVCDecoderConfigurationRecord from Annex-B VPS/SPS/PPS payloads. */
    @JvmStatic external fun nativeBuildHvcC(vps: ByteArray, sps: ByteArray, pps: ByteArray): ByteArray?
}
