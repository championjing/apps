/* SPDX-License-Identifier: Apache-2.0 */
/* Copyright 2026 OpenCineCam contributors */

package com.librestatic.opencinecam.media.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRouting
import android.os.Handler
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** True when the native low-latency input can be opened on this device (its library loads). */
fun lowLatencyInputAvailable(): Boolean = AAudioNative.isAvailable

/** Which properties of a built `AudioRecord` must equal the request; anything else is refused. */
enum class PcmFormatCheck { NONE, SAMPLE_RATE, RATE_AND_CHANNELS, EXACT }

/** What a read loop asks [PcmInputs.open] for. */
class PcmInputRequest(
    val source: AudioSourceSelection,
    val sampleRateHz: Int,
    val channels: Int,
    /** The `AudioFormat.ENCODING_*` of the take: what [PcmInput.read] must deliver. */
    val encoding: Int,
    /** The `AudioRecord` buffer; the low-latency input keeps its own capacity. */
    val bufferBytes: Int,
    /** The input the take asked for, already resolved; null lets the platform route. */
    val preferredDevice: AudioDeviceInfo?,
    /** The `AudioRecord` source; [source]'s own unless the caller only knows the platform value. */
    val androidSource: Int = source.androidSource,
    /** Names the input in failure messages, e.g. `FLAC AudioRecord`. */
    val label: String = "AudioRecord",
    val formatCheck: PcmFormatCheck = PcmFormatCheck.EXACT,
    /** The failure when the `AudioRecord` does not initialize; loops keep the message they always had. */
    val initializationFailure: String = "$label initialization failed.",
    /** The failure when the `AudioRecord` refuses [preferredDevice], given its id. */
    val deviceRejected: (Int) -> String = { id -> "$label rejected audio input $id." },
)

class OpenedPcmInput(
    val input: PcmInput,
    /** Null when the input is what the source asked for; otherwise why it is the `AudioRecord` fallback. */
    val fallbackReason: String?,
    /**
     * Bits the microphone path delivered, whatever the take's container holds: the low-latency inputs report
     * their own (24 for the 24-bit capture's I24 and float grades, 16 for its I16 grade and the PCM16 input),
     * the `AudioRecord` fallback the take's.
     */
    val captureBits: Int,
)

/** How [PcmInputs.open] serves a request. */
internal enum class PcmInputRoute { AUDIO_RECORD, LOW_LATENCY, EXTERNAL_FALLBACK }

/**
 * The low-latency AAudio input serves the built-in microphones and the USB inputs (ADR-0038
 * overturns the external half of PLAN-074 decision 2): the source project's verified path is the
 * UNPROCESSED 24-bit capture of a USB microphone. Every other external input keeps `AudioRecord`,
 * which routes to it and carries its formats.
 */
internal fun pcmInputRoute(lowLatency: Boolean, preferredDeviceType: Int?): PcmInputRoute {
    if (!lowLatency) return PcmInputRoute.AUDIO_RECORD
    if (preferredDeviceType == null) return PcmInputRoute.LOW_LATENCY
    return when (audioInputKind(preferredDeviceType)) {
        AudioInputKind.BUILT_IN, AudioInputKind.USB -> PcmInputRoute.LOW_LATENCY
        else -> PcmInputRoute.EXTERNAL_FALLBACK
    }
}

/** Bits per sample of an `AudioFormat.ENCODING_*` the read loops use. */
internal fun pcmEncodingBits(encoding: Int): Int = when (encoding) {
    AudioFormat.ENCODING_PCM_16BIT -> 16
    AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
    AudioFormat.ENCODING_PCM_FLOAT -> 32
    else -> throw IllegalArgumentException("Unsupported PCM encoding $encoding.")
}

/** Opens the PCM input of a read loop (PLAN-074 decision 3). */
object PcmInputs {
    const val FALLBACK_EXTERNAL_INPUT = "external-input"
    private const val TAG = "PcmInputs"

    /**
     * Opens what [request] asks for. A source other than [AudioSourceSelection.LOW_LATENCY] builds an
     * `AudioRecord` exactly as the read loops always did. The low-latency source opens the 24-bit
     * native input on a built-in or a USB microphone (ADR-0038): it serves a PCM16 take by dropping
     * each S24_LE sample's low byte and a 24-bit packed one byte-exactly. A float take — or a refusal —
     * falls to the PCM16 native input, and a refusal there to `AudioRecord` with
     * [AudioSourceSelection.androidSource], saying why in [OpenedPcmInput.fallbackReason].
     *
     * Callers check `RECORD_AUDIO` first. Throws [IllegalStateException] when the `AudioRecord` does
     * not initialize, differs from the request or refuses the preferred device.
     */
    fun open(request: PcmInputRequest): OpenedPcmInput {
        val bits = pcmEncodingBits(request.encoding)
        return when (pcmInputRoute(request.source.lowLatency, request.preferredDevice?.type)) {
            PcmInputRoute.AUDIO_RECORD -> OpenedPcmInput(openAudioRecord(request), null, bits)
            PcmInputRoute.EXTERNAL_FALLBACK -> fallback(request, FALLBACK_EXTERNAL_INPUT, null, bits)
            PcmInputRoute.LOW_LATENCY -> try {
                openLowLatency(request)
            } catch (refused: PcmInputUnavailableException) {
                fallback(request, refused.reason, refused, bits)
            }
        }
    }

    /**
     * The low-latency route: the 24-bit capture first (ADR-0038), then the PCM16 one, each refused
     * input falling to the next. [OpenedPcmInput.captureBits] reports the source's own bits, never
     * the take's.
     */
    private fun openLowLatency(request: PcmInputRequest): OpenedPcmInput =
        open24Bit(request) ?: openPcm16(request)

    /**
     * The 24-bit capture attempt, or null when the library is missing or the capture refused. The
     * capture serves a PCM16 request by dropping each S24_LE sample's low byte (an exact right
     * shift by eight, never a rounding) and a 24-bit packed request byte-exactly; a float request
     * keeps the PCM16 input, whose widening it has always used.
     */
    private fun open24Bit(request: PcmInputRequest): OpenedPcmInput? {
        if (!AAudio24Native.isAvailable) return null
        val native = try {
            Aaudio24PcmInput.open(request.sampleRateHz, request.channels, deviceId = request.preferredDevice?.id)
        } catch (refused: PcmInputUnavailableException) {
            Log.w(TAG, "24-bit input not used (${refused.reason}).", refused)
            return null
        }
        Log.i(TAG, "24-bit input open: source format ${native.srcFormat}, sharing mode ${native.sharingMode}, " +
            "performance mode ${native.performanceMode}, burst ${native.framesPerBurst} frames, " +
            "capacity ${native.bufferCapacityFrames} frames.")
        val input = when {
            native.encoding == request.encoding -> native
            request.encoding == AudioFormat.ENCODING_PCM_16BIT -> try {
                NarrowingPcmInput(native)
            } catch (failure: Throwable) {
                native.close()
                throw failure
            }
            else -> {
                native.close()
                Log.w(TAG, "24-bit input not used: it does not serve a ${pcmEncodingName(request.encoding)} take.")
                null
            }
        }
        return input?.let { OpenedPcmInput(it, null, native.captureBits) }
    }

    /** The PCM16 native input, widened to a wider take exactly as it always was. */
    private fun openPcm16(request: PcmInputRequest): OpenedPcmInput {
        val native = AAudioPcmInput.open(request.sampleRateHz, request.channels, deviceId = request.preferredDevice?.id)
        Log.i(TAG, "Native input open: performance mode ${native.performanceMode}, burst ${native.framesPerBurst} frames, " +
            "capacity ${native.bufferCapacityFrames} frames.")
        val input = if (request.encoding == AudioFormat.ENCODING_PCM_16BIT) native else try {
            WideningPcmInput(native, request.encoding)
        } catch (failure: Throwable) {
            native.close()
            throw failure
        }
        return OpenedPcmInput(input, null, 16)
    }

    /** The `AudioFormat.ENCODING_*` a failure message names. */
    internal fun pcmEncodingName(encoding: Int): String = when (encoding) {
        AudioFormat.ENCODING_PCM_16BIT -> "PCM16"
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> "24-bit packed"
        AudioFormat.ENCODING_PCM_FLOAT -> "float"
        else -> "encoding $encoding"
    }

    private fun fallback(request: PcmInputRequest, reason: String, cause: Throwable?, bits: Int): OpenedPcmInput {
        Log.w(TAG, "Low-latency input not used ($reason); recording through AudioRecord source ${request.androidSource}.", cause)
        return OpenedPcmInput(openAudioRecord(request), reason, bits)
    }

    @SuppressLint("MissingPermission")
    private fun openAudioRecord(request: PcmInputRequest): AudioRecordPcmInput {
        val mask = if (request.channels == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val record = AudioRecord.Builder()
            .setAudioSource(request.androidSource)
            .setAudioFormat(AudioFormat.Builder()
                .setSampleRate(request.sampleRateHz)
                .setEncoding(request.encoding)
                .setChannelMask(mask)
                .build())
            .setBufferSizeInBytes(request.bufferBytes)
            .build()
        try {
            check(record.state == AudioRecord.STATE_INITIALIZED) { request.initializationFailure }
            val rateMatches = record.sampleRate == request.sampleRateHz
            val channelsMatch = record.channelCount == request.channels
            when (request.formatCheck) {
                PcmFormatCheck.NONE -> Unit
                PcmFormatCheck.SAMPLE_RATE -> check(rateMatches) { "${request.label} sample rate differs from the request." }
                PcmFormatCheck.RATE_AND_CHANNELS -> check(rateMatches && channelsMatch) {
                    "${request.label} PCM format differs from the request."
                }
                PcmFormatCheck.EXACT -> check(rateMatches && channelsMatch && record.audioFormat == request.encoding) {
                    "${request.label} actual PCM format differs from requested lossless format."
                }
            }
            request.preferredDevice?.let { device ->
                check(record.setPreferredDevice(device)) { request.deviceRejected(device.id) }
            }
            return AudioRecordPcmInput(record)
        } catch (failure: Throwable) {
            runCatching { record.release() }
            throw failure
        }
    }
}

/**
 * A PCM16 input delivered as a wider take encoding (PLAN-074 decision 5): 24-bit packed (sample << 8)
 * or float (sample / 32768). The 16-bit samples are read into a buffer of its own, then widened into
 * the caller's; byte counts are converted both ways in whole frames. Everything else is [wrapped]'s.
 */
class WideningPcmInput(val wrapped: PcmInput, override val encoding: Int) : PcmInput {
    init {
        require(wrapped.encoding == AudioFormat.ENCODING_PCM_16BIT) { "Only a PCM16 input can be widened." }
        require(encoding == AudioFormat.ENCODING_PCM_24BIT_PACKED || encoding == AudioFormat.ENCODING_PCM_FLOAT) {
            "PCM16 widens only to 24-bit packed or float, not encoding $encoding."
        }
    }

    private val outputBytesPerSample = pcmEncodingBits(encoding) / 8
    private val inputFrameBytes = wrapped.channels * 2
    private val outputFrameBytes = wrapped.channels * outputBytesPerSample
    // Grows to the largest read asked for; allocated on the first read, not per buffer.
    private var pcm16: ByteBuffer = ByteBuffer.allocateDirect(0)

    override val sampleRateHz: Int get() = wrapped.sampleRateHz
    override val channels: Int get() = wrapped.channels
    override val audioSessionId: Int? get() = wrapped.audioSessionId
    override val routedDeviceId: Int? get() = wrapped.routedDeviceId
    override val path: PcmInputPath get() = wrapped.path
    override val overrunCount: Int get() = wrapped.overrunCount

    override fun start() = wrapped.start()

    override fun read(buffer: ByteBuffer, byteCount: Int): Int {
        val frames = byteCount / outputFrameBytes
        if (frames <= 0 || byteCount > buffer.capacity()) return PcmInput.ERROR_INVALID
        val inputBytes = frames * inputFrameBytes
        if (pcm16.capacity() < inputBytes) pcm16 = ByteBuffer.allocateDirect(inputBytes).order(ByteOrder.LITTLE_ENDIAN)
        val read = wrapped.read(pcm16, inputBytes)
        if (read <= 0) return read
        val out = outputView(buffer)
        val samples = read / inputFrameBytes * wrapped.channels
        for (index in 0 until samples) {
            val sample = pcm16.getShort(index * 2).toInt()
            val offset = index * outputBytesPerSample
            if (encoding == AudioFormat.ENCODING_PCM_24BIT_PACKED) {
                out.put(offset, 0)
                out.put(offset + 1, sample.toByte())
                out.put(offset + 2, (sample shr 8).toByte())
            } else {
                val bits = java.lang.Float.floatToRawIntBits(sample / 32768f)
                out.put(offset, bits.toByte())
                out.put(offset + 1, (bits shr 8).toByte())
                out.put(offset + 2, (bits shr 16).toByte())
                out.put(offset + 3, (bits shr 24).toByte())
            }
        }
        return samples * outputBytesPerSample
    }

    // Absolute puts stop at the limit, but a read fills up to the capacity; the view spans it without touching the caller's.
    private var viewSource: ByteBuffer? = null
    private var view: ByteBuffer? = null

    private fun outputView(buffer: ByteBuffer): ByteBuffer {
        val cached = view
        val out = if (cached != null && viewSource === buffer) cached else buffer.duplicate().also {
            view = it
            viewSource = buffer
        }
        out.clear()
        return out
    }

    override fun timestamp(out: PcmInputTimestamp): Boolean = wrapped.timestamp(out)

    override fun stop() = wrapped.stop()

    override fun close() = wrapped.close()
}

/**
 * A 24-bit packed input delivered as PCM16 (the audio pipeline migration's P1,
 * `docs/plans/2026-11-30-audio-pipeline-migration.md`): each S24_LE sample's top 16 bits, an exact
 * right shift by eight — the low byte is dropped, never rounded, and the other way never widens a
 * 16-bit source to impersonate 24-bit (ADR-0038). The 24-bit samples are read into a buffer of its
 * own, then narrowed into the caller's; byte counts are converted both ways in whole frames.
 * Everything else is [wrapped]'s.
 */
class NarrowingPcmInput(val wrapped: PcmInput) : PcmInput {
    init {
        require(wrapped.encoding == AudioFormat.ENCODING_PCM_24BIT_PACKED) { "Only a 24-bit packed input can be narrowed." }
    }

    private val inputFrameBytes = wrapped.channels * 3
    private val outputFrameBytes = wrapped.channels * 2
    // Grows to the largest read asked for; allocated on the first read, not per buffer.
    private var s24: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.LITTLE_ENDIAN)

    override val sampleRateHz: Int get() = wrapped.sampleRateHz
    override val channels: Int get() = wrapped.channels
    override val encoding: Int get() = AudioFormat.ENCODING_PCM_16BIT
    override val audioSessionId: Int? get() = wrapped.audioSessionId
    override val routedDeviceId: Int? get() = wrapped.routedDeviceId
    override val path: PcmInputPath get() = wrapped.path
    override val overrunCount: Int get() = wrapped.overrunCount

    override fun start() = wrapped.start()

    override fun read(buffer: ByteBuffer, byteCount: Int): Int {
        val frames = byteCount / outputFrameBytes
        if (frames <= 0 || byteCount > buffer.capacity()) return PcmInput.ERROR_INVALID
        val inputBytes = frames * inputFrameBytes
        if (s24.capacity() < inputBytes) s24 = ByteBuffer.allocateDirect(inputBytes).order(ByteOrder.LITTLE_ENDIAN)
        val read = wrapped.read(s24, inputBytes)
        if (read <= 0) return read
        val out = outputView(buffer)
        val samples = read / inputFrameBytes * wrapped.channels
        for (index in 0 until samples) {
            val offset = index * 3
            var value = (s24.get(offset).toInt() and 255) or
                ((s24.get(offset + 1).toInt() and 255) shl 8) or
                ((s24.get(offset + 2).toInt() and 255) shl 16)
            if (value and 0x800000 != 0) value -= 0x1000000
            out.putShort(index * 2, (value shr 8).toShort())
        }
        return samples * 2
    }

    // Absolute puts stop at the limit, but a read fills up to the capacity; the view spans it without touching the caller's.
    private var viewSource: ByteBuffer? = null
    private var view: ByteBuffer? = null

    private fun outputView(buffer: ByteBuffer): ByteBuffer {
        val cached = view
        val out = if (cached != null && viewSource === buffer) cached else {
            val duplicate = buffer.duplicate()
            // A duplicate does not carry the original's byte order; without this a little-endian
            // buffer's samples would be byte-swapped by the short puts below.
            duplicate.order(buffer.order())
            view = duplicate
            viewSource = buffer
            duplicate
        }
        out.clear()
        return out
    }

    override fun timestamp(out: PcmInputTimestamp): Boolean = wrapped.timestamp(out)

    override fun stop() = wrapped.stop()

    override fun close() = wrapped.close()
}

/**
 * The [AudioRouting] an [AudioInputRouteGuard] attaches to. An `AudioRecord` input is its own; any
 * other input gets a view whose routed device is [PcmInput.routedDeviceId], with no preferred device
 * and no routing callbacks: a lost native device shows as [PcmInput.ERROR_DEAD] from a read, and the
 * guard's own device callback still sees a requested input that is removed.
 */
fun PcmInput.audioRouting(context: Context): AudioRouting = when (this) {
    is AudioRecordPcmInput -> audioRecord
    is WideningPcmInput -> wrapped.audioRouting(context)
    else -> PcmInputRouting(context.applicationContext, this)
}

private class PcmInputRouting(private val context: Context, private val input: PcmInput) : AudioRouting {
    override fun setPreferredDevice(deviceInfo: AudioDeviceInfo?): Boolean = false

    override fun getPreferredDevice(): AudioDeviceInfo? = null

    override fun getRoutedDevice(): AudioDeviceInfo? = input.routedDeviceId?.let { id ->
        context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.id == id }
    }

    override fun addOnRoutingChangedListener(listener: AudioRouting.OnRoutingChangedListener?, handler: Handler?) = Unit

    override fun removeOnRoutingChangedListener(listener: AudioRouting.OnRoutingChangedListener?) = Unit
}
