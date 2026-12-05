/* SPDX-License-Identifier: Apache-2.0 */
/* Copyright 2026 OpenCineCam contributors */

package com.librestatic.opencinecam.media.audio

import android.media.AudioFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** The pure half of the 24-bit capture (`AAudio24PcmInput.kt`): the mappings the JNI values go through. */
class AAudio24PcmInputTest {
    private fun stream(
        sampleRateHz: Int = 48_000,
        channels: Int = 2,
        srcFormat: Int = AAudio24Native.AAUDIO_FORMAT_PCM_I24_PACKED,
        ringBytesPerSample: Int = 3,
        deviceId: Int = 0,
        performanceMode: Int = AAudio24Native.AAUDIO_PERFORMANCE_MODE_LOW_LATENCY,
    ) = Aaudio24StreamInfo(
        sampleRateHz = sampleRateHz,
        channels = channels,
        srcFormat = srcFormat,
        ringBytesPerSample = ringBytesPerSample,
        deviceId = deviceId,
        sharingMode = 0,
        performanceMode = performanceMode,
        framesPerBurst = 48,
        sessionId = 0,
        bufferCapacityFrames = 1024,
    )

    @Test
    fun mapsTheRingSampleWidthToTheTakeEncoding() {
        assertEquals(AudioFormat.ENCODING_PCM_24BIT_PACKED, aaudio24Encoding(3))
        assertEquals(AudioFormat.ENCODING_PCM_16BIT, aaudio24Encoding(2))
        assertThrows(IllegalArgumentException::class.java) { aaudio24Encoding(4) }
    }

    @Test
    fun reportsTheCaptureBitsOfEachGrade() {
        assertEquals(24, aaudio24CaptureBits(AAudio24Native.AAUDIO_FORMAT_PCM_I24_PACKED))
        assertEquals(24, aaudio24CaptureBits(AAudio24Native.AAUDIO_FORMAT_PCM_FLOAT))
        assertEquals(16, aaudio24CaptureBits(AAudio24Native.AAUDIO_FORMAT_PCM_I16))
    }

    @Test
    fun mapsNativeReadResults() {
        assertEquals(48, aaudio24ReadResult(48))
        assertEquals(0, aaudio24ReadResult(AAudio24Native.AAUDIO_ERROR_TIMEOUT))
        assertEquals(PcmInput.ERROR_DEAD, aaudio24ReadResult(AAudio24Native.AAUDIO_ERROR_DISCONNECTED))
        assertEquals(PcmInput.ERROR_INVALID, aaudio24ReadResult(-890))
    }

    @Test
    fun refusesStreamsThatDifferFromTheRequest() {
        assertNull(aaudio24StreamRefusal(48_000, 2, null, stream()))
        assertNull(aaudio24StreamRefusal(48_000, 2, 5, stream(deviceId = 5)))
        // A stream that reports no device (0, unspecified) is accepted, whatever was asked.
        assertNull(aaudio24StreamRefusal(48_000, 2, 7, stream(deviceId = 0)))
        assertEquals(
            PcmInputUnavailableException.REASON_SAMPLE_RATE_MISMATCH,
            aaudio24StreamRefusal(48_000, 2, null, stream(sampleRateHz = 44_100)))
        assertEquals(
            PcmInputUnavailableException.REASON_CHANNEL_MISMATCH,
            aaudio24StreamRefusal(48_000, 2, null, stream(channels = 1)))
        assertEquals(
            PcmInputUnavailableException.REASON_FORMAT_MISMATCH,
            aaudio24StreamRefusal(48_000, 2, null, stream(ringBytesPerSample = 4)))
        assertEquals(
            PcmInputUnavailableException.REASON_NOT_LOW_LATENCY,
            aaudio24StreamRefusal(48_000, 2, null, stream(performanceMode = 10)))
        assertEquals(
            PcmInputUnavailableException.REASON_DEVICE_MISMATCH,
            aaudio24StreamRefusal(48_000, 2, 7, stream(deviceId = 5)))
    }
}
