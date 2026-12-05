/* SPDX-License-Identifier: Apache-2.0 */
/* Copyright 2026 OpenCineCam contributors */

package com.librestatic.opencinecam.media.audio

import android.media.AudioFormat
import android.util.Log
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * The 24-bit half of `libocc_aaudio.so`'s JNI surface (`media/src/main/cpp/occ_aaudio24_jni.cpp`,
 * ADR-0038). The library loads on first use of [isAvailable]; host JVM tests and Robolectric have
 * no such library, so [isAvailable] is false there and nothing below may be called.
 * [Aaudio24PcmInput] is the public entry point.
 */
// The JNI surface is one declaration per native entry point; it is wider than the rule's budget
// because the 24-bit capture carries levels, overrun and timestamp-fallback of its own.
@Suppress("TooManyFunctions")
internal object AAudio24Native {    val isAvailable: Boolean by lazy {
        try {
            System.loadLibrary("occ_aaudio")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    // aaudio_result_t and enum values from <aaudio/AAudio.h>.
    const val AAUDIO_OK = 0
    const val AAUDIO_ERROR_DISCONNECTED = -899
    const val AAUDIO_ERROR_TIMEOUT = -885
    const val AAUDIO_FORMAT_PCM_I16 = 1
    const val AAUDIO_FORMAT_PCM_FLOAT = 2
    const val AAUDIO_FORMAT_PCM_I24_PACKED = 3
    const val AAUDIO_PERFORMANCE_MODE_LOW_LATENCY = 12
    const val AAUDIO_INPUT_PRESET_UNPROCESSED = 9

    // Indices of the int[] nativeDescribe fills, as occ_aaudio24_jni.cpp lays them out.
    const val INFO_RATE = 0
    const val INFO_CHANNELS = 1
    const val INFO_SRC_FORMAT = 2
    const val INFO_RING_BYTES_PER_SAMPLE = 3
    const val INFO_DEVICE_ID = 4
    const val INFO_SHARING_MODE = 5
    const val INFO_PERFORMANCE_MODE = 6
    const val INFO_FRAMES_PER_BURST = 7
    const val INFO_SESSION_ID = 8
    const val INFO_BUFFER_CAPACITY = 9
    const val INFO_COUNT = 10

    /** Returns the capture handle, or 0 with the last `aaudio_result_t` in `result[0]`. */
    @JvmStatic external fun nativeOpen(
        sampleRate: Int,
        channels: Int,
        /** 0 lets the platform route. */
        deviceId: Int,
        inputPreset: Int,
        result: IntArray,
    ): Long

    /** Fills [out] (`INFO_COUNT` ints, `INFO_*` indices); false for a 0 handle. */
    @JvmStatic external fun nativeDescribe(handle: Long, out: IntArray): Boolean

    @JvmStatic external fun nativeStart(handle: Long): Int

    @JvmStatic external fun nativeStop(handle: Long): Int

    /** Bytes read into the start of [buffer] (whole frames, fewer or 0 on a timeout), or a negative `aaudio_result_t`. */
    @JvmStatic external fun nativeRead(handle: Long, buffer: ByteBuffer, byteCount: Int, timeoutNanos: Long): Int

    /** `out[0]` frame position, `out[1]` CLOCK_BOOTTIME nanoseconds; false while none is published. */
    @JvmStatic external fun nativeGetTimestamp(handle: Long, out: LongArray): Boolean

    /** Peak/RMS (dBFS) and clip counts per channel (L, R), read-and-reset; [out] holds at least six floats. */
    @JvmStatic external fun nativeGetLevels(handle: Long, out: FloatArray)

    /** Ring overruns: the feeder fell behind and audio was dropped. */
    @JvmStatic external fun nativeOverrunCount(handle: Long): Int

    /** The frames the read thread moved into the ring since the start. */
    @JvmStatic external fun nativeFramesProduced(handle: Long): Long

    /** True once consecutive timestamp faults switched the caller to counting frames itself. */
    @JvmStatic external fun nativeTimestampFallback(handle: Long): Boolean

    /** Frees the capture; the handle must not be used again. */
    @JvmStatic external fun nativeClose(handle: Long)

    @JvmStatic external fun nativeResultText(result: Int): String

    /** `AAudio_convertResultToText`, or the number when the library gives no text. */
    fun resultText(result: Int): String =
        runCatching { nativeResultText(result) }.getOrDefault("").ifEmpty { "$result" }
}

/** What the 24-bit capture opened as, read back after the open. */
internal data class Aaudio24StreamInfo(
    val sampleRateHz: Int,
    val channels: Int,
    /** The `aaudio_format_t` the negotiation chain landed on: I24_PACKED, FLOAT or I16. */
    val srcFormat: Int,
    /** Bytes per sample the ring carries: 3 for the I24 and float grades, 2 for I16. */
    val ringBytesPerSample: Int,
    val deviceId: Int,
    val sharingMode: Int,
    val performanceMode: Int,
    val framesPerBurst: Int,
    val sessionId: Int,
    val bufferCapacityFrames: Int,
)

/**
 * The take encoding of what the ring carries (ADR-0038): 3-byte S24_LE samples pack 24-bit and
 * 2-byte ones are PCM16 — a 16-bit source is never widened to impersonate 24-bit.
 */
internal fun aaudio24Encoding(ringBytesPerSample: Int): Int = when (ringBytesPerSample) {
    3 -> AudioFormat.ENCODING_PCM_24BIT_PACKED
    2 -> AudioFormat.ENCODING_PCM_16BIT
    else -> throw IllegalArgumentException("The ring carries $ringBytesPerSample bytes per sample.")
}

/** Bits of the source the take records: the I24 and float grades carry 24, the I16 grade 16. */
internal fun aaudio24CaptureBits(srcFormat: Int): Int =
    if (srcFormat == AAudio24Native.AAUDIO_FORMAT_PCM_I16) 16 else 24

/**
 * `nativeRead` results as [PcmInput.read] reports them: bytes stay bytes, a timeout with nothing
 * there is 0, a disconnected capture is [PcmInput.ERROR_DEAD] and every other negative
 * `aaudio_result_t` [PcmInput.ERROR_INVALID].
 */
internal fun aaudio24ReadResult(result: Int): Int = when {
    result >= 0 -> result
    result == AAudio24Native.AAUDIO_ERROR_TIMEOUT -> 0
    result == AAudio24Native.AAUDIO_ERROR_DISCONNECTED -> PcmInput.ERROR_DEAD
    else -> PcmInput.ERROR_INVALID
}

/**
 * Why an opened 24-bit capture is refused, or null when it carries what was asked: AAudio may open
 * a stream that differs from the request, and such a stream would resample or remix. A stream that
 * lost the low-latency mode is refused too — on the Razr the audio server then reopens it on the
 * ordinary input, where `UNPROCESSED` is one microphone on both channels with 18 dB of codec gain:
 * the path that clips, not the one the bundled equaliser was measured on. So is a stream routed to
 * another device than [requestedDeviceId]: nothing would move the read to the requested one, and
 * the route guard would only flag the take while it records the wrong input. A stream that reports
 * no device (0, unspecified) is accepted, as the guard leaves such a route unconfirmed.
 */
internal fun aaudio24StreamRefusal(
    requestedRateHz: Int,
    requestedChannels: Int,
    requestedDeviceId: Int?,
    stream: Aaudio24StreamInfo,
): String? = when {
    stream.sampleRateHz != requestedRateHz -> PcmInputUnavailableException.REASON_SAMPLE_RATE_MISMATCH
    stream.channels != requestedChannels -> PcmInputUnavailableException.REASON_CHANNEL_MISMATCH
    stream.ringBytesPerSample != 3 && stream.ringBytesPerSample != 2 ->
        PcmInputUnavailableException.REASON_FORMAT_MISMATCH
    stream.performanceMode != AAudio24Native.AAUDIO_PERFORMANCE_MODE_LOW_LATENCY ->
        PcmInputUnavailableException.REASON_NOT_LOW_LATENCY
    requestedDeviceId != null && stream.deviceId > 0 && stream.deviceId != requestedDeviceId ->
        PcmInputUnavailableException.REASON_DEVICE_MISMATCH
    else -> null
}

/**
 * The 24-bit AAudio capture (ADR-0038, `docs/plans/2026-11-30-audio-pipeline-migration.md` §3.1):
 * one native read thread moves frames from an EXCLUSIVE, low-latency, UNPROCESSED input stream
 * through the I24_PACKED -> FLOAT -> I16 negotiation into a 4 MiB SPSC ring the feeder drains
 * through [read]. The I24 and float grades land in the ring as S24_LE — I24 byte-exact, float
 * through one fixed deterministic rounding — and I16 keeps its untouched S16_LE bytes;
 * [encoding] tells which, [captureBits] the source's own bits.
 *
 * The timestamp is CLOCK_BOOTTIME (the `CaptureEpochClock` contract), monotonically checked in the
 * native layer: a single failed or regressed sample is swallowed and the last valid one served, and
 * only five faults in a row switch the caller to counting frames itself ([timestampFallback] and
 * [framesProduced]) — a glitch cannot kill the take.
 *
 * [close] may be called from another thread while [read] is blocked: it stops the capture first,
 * then takes the write lock, so a blocked read leaves before the instance is freed.
 */
class Aaudio24PcmInput private constructor(
    handle: Long,
    private val info: Aaudio24StreamInfo,
    /** The `aaudio_input_preset_t` the capture was opened with. */
    val inputPreset: Int,
) : PcmInput {
    private val lock = ReentrantReadWriteLock()
    private val closed = AtomicBoolean(false)
    // Read under the read lock, cleared under the write lock.
    private var handle: Long = handle
    private val stamp = LongArray(2)

    override val sampleRateHz: Int get() = info.sampleRateHz
    override val channels: Int get() = info.channels
    override val encoding: Int get() = aaudio24Encoding(info.ringBytesPerSample)
    override val audioSessionId: Int? get() = info.sessionId.takeIf { it > 0 }
    override val routedDeviceId: Int? get() = info.deviceId.takeIf { it > 0 }
    override val path: PcmInputPath get() = PcmInputPath.AAUDIO_LOW_LATENCY

    /** The `aaudio_format_t` the negotiation chain landed on: the passthrough grade. */
    val srcFormat: Int get() = info.srcFormat

    /** Bits the microphone path delivered: 24 for the I24 and float grades, 16 for I16. */
    val captureBits: Int get() = aaudio24CaptureBits(info.srcFormat)

    /** The `aaudio_sharing_mode_t` the capture reports; EXCLUSIVE was asked. */
    val sharingMode: Int get() = info.sharingMode

    /** The `aaudio_performance_mode_t` the capture reports; always low latency once opened. */
    val performanceMode: Int get() = info.performanceMode
    val framesPerBurst: Int get() = info.framesPerBurst
    val bufferCapacityFrames: Int get() = info.bufferCapacityFrames

    /** Ring overruns: the feeder fell behind and audio was dropped; 0 once closed. */
    override val overrunCount: Int
        get() = lock.read { val h = handle; if (h == 0L) 0 else AAudio24Native.nativeOverrunCount(h) }

    /** The frames that reached the ring since the start; the fallback estimate counts from this. */
    val framesProduced: Long
        get() = lock.read { val h = handle; if (h == 0L) 0 else AAudio24Native.nativeFramesProduced(h) }

    /** True once consecutive timestamp faults switched the caller to counting frames itself. */
    val timestampFallback: Boolean
        get() = lock.read { val h = handle; h != 0L && AAudio24Native.nativeTimestampFallback(h) }

    private val frameBytes = info.channels * info.ringBytesPerSample

    override fun start() {
        val result = lock.read {
            val h = handle
            check(h != 0L && !closed.get()) { "The 24-bit input is closed." }
            AAudio24Native.nativeStart(h)
        }
        check(result == AAudio24Native.AAUDIO_OK) { "The 24-bit input did not start: ${AAudio24Native.resultText(result)}." }
    }

    override fun read(buffer: ByteBuffer, byteCount: Int): Int {
        if (byteCount <= 0 || byteCount % frameBytes != 0) return PcmInput.ERROR_INVALID
        if (!buffer.isDirect || byteCount > buffer.capacity()) return PcmInput.ERROR_INVALID
        return lock.read {
            val h = handle
            if (h == 0L || closed.get()) PcmInput.ERROR_DEAD
            else aaudio24ReadResult(AAudio24Native.nativeRead(h, buffer, byteCount, READ_TIMEOUT_NS))
        }
    }

    override fun timestamp(out: PcmInputTimestamp): Boolean = lock.read {
        val h = handle
        if (h == 0L) return false
        synchronized(stamp) {
            if (!AAudio24Native.nativeGetTimestamp(h, stamp)) return false
            out.framePosition = stamp[0]
            out.nanoTime = stamp[1]
        }
        true
    }

    /** Fills [out] (at least six floats) with the peak/RMS dBFS and clip counts of both channels, read-and-reset. */
    fun levels(out: FloatArray) {
        require(out.size >= 6) { "The levels need six floats." }
        lock.read {
            val h = handle
            if (h != 0L) AAudio24Native.nativeGetLevels(h, out)
        }
    }

    override fun stop() {
        lock.read { val h = handle; if (h != 0L) AAudio24Native.nativeStop(h) }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        // Stopping wakes a blocked read sooner; the write lock then waits for it to leave.
        stop()
        lock.write {
            val h = handle
            handle = 0L
            Log.i("OccAAudio24Input", "24-bit input closed after ${if (h == 0L) 0 else AAudio24Native.nativeOverrunCount(h)} overruns.")
            AAudio24Native.nativeClose(h)
        }
    }

    companion object {
        const val INPUT_PRESET_UNPROCESSED = AAudio24Native.AAUDIO_INPUT_PRESET_UNPROCESSED

        /** A blocking read gives up after this long and reports what the ring held. */
        const val READ_TIMEOUT_NS = 500_000_000L

        /**
         * Opens the 24-bit capture through the I24_PACKED -> FLOAT -> I16 negotiation chain, or
         * throws [PcmInputUnavailableException] when the library is missing, the open fails, the
         * stream is not what was asked (see [PcmInputUnavailableException.reason]) or it cannot
         * carry the request; a refused capture is closed before the throw.
         *
         * [deviceId] null lets the platform route. Callers check `RECORD_AUDIO` themselves before
         * calling.
         */
        fun open(
            sampleRateHz: Int,
            channels: Int,
            deviceId: Int? = null,
            inputPreset: Int = INPUT_PRESET_UNPROCESSED,
        ): Aaudio24PcmInput {
            require(sampleRateHz > 0 && channels > 0) { "Invalid 24-bit request: $sampleRateHz Hz, $channels channels." }
            if (!AAudio24Native.isAvailable) {
                fail(PcmInputUnavailableException.REASON_NATIVE_LIBRARY, "libocc_aaudio.so did not load.")
            }
            val result = IntArray(1)
            val handle = AAudio24Native.nativeOpen(sampleRateHz, channels, deviceId ?: 0, inputPreset, result)
            if (handle == 0L) {
                fail(
                    PcmInputUnavailableException.REASON_OPEN_FAILED_PREFIX + result[0],
                    "The 24-bit input did not open: ${AAudio24Native.resultText(result[0])}.")
            }
            try {
                val values = IntArray(AAudio24Native.INFO_COUNT)
                if (!AAudio24Native.nativeDescribe(handle, values)) {
                    fail(PcmInputUnavailableException.REASON_DESCRIBE_FAILED, "The 24-bit input could not be described.")
                }
                val info = Aaudio24StreamInfo(
                    sampleRateHz = values[AAudio24Native.INFO_RATE],
                    channels = values[AAudio24Native.INFO_CHANNELS],
                    srcFormat = values[AAudio24Native.INFO_SRC_FORMAT],
                    ringBytesPerSample = values[AAudio24Native.INFO_RING_BYTES_PER_SAMPLE],
                    deviceId = values[AAudio24Native.INFO_DEVICE_ID],
                    sharingMode = values[AAudio24Native.INFO_SHARING_MODE],
                    performanceMode = values[AAudio24Native.INFO_PERFORMANCE_MODE],
                    framesPerBurst = values[AAudio24Native.INFO_FRAMES_PER_BURST],
                    sessionId = values[AAudio24Native.INFO_SESSION_ID],
                    bufferCapacityFrames = values[AAudio24Native.INFO_BUFFER_CAPACITY],
                )
                aaudio24StreamRefusal(sampleRateHz, channels, deviceId?.takeIf { it > 0 }, info)?.let { reason ->
                    fail(reason, "The 24-bit input refused ($reason): $info.")
                }
                return Aaudio24PcmInput(handle, info, inputPreset)
            } catch (refused: Throwable) {
                AAudio24Native.nativeClose(handle)
                throw refused
            }
        }

        private fun fail(reason: String, message: String): Nothing =
            throw PcmInputUnavailableException(reason, message)
    }
}
