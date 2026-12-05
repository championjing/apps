/* SPDX-License-Identifier: Apache-2.0 */
/* Copyright 2026 OpenCineCam contributors */

package com.librestatic.opencinecam.media.video

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Remuxes one encoded HEVC video and one 24-bit PCM WAV sidecar into a single MOV: the video
 * track is the original encoded stream, copied sample by sample, and the audio is QuickTime
 * `in24` lossless PCM. This is the xiaomi15U-V reference layout without re-encoding either track.
 *
 * The moving parts are on purpose narrow: only HEVC video and plain PCM (16 or 24-bit) WAV are
 * accepted. Anything else throws, and the caller may fall back to an AAC MP4.
 */
@Suppress("TooManyFunctions")
object LosslessMovMuxer {
    const val VIDEO_MIME_HEVC = "video/hevc"

    /** What the remux wrote: the video access units and the audio frames claimed by the MOV. */
    data class Result(val videoFrames: Int, val audioFrames: Long)

    fun isAvailable(): Boolean = MovAudioMuxerNative.isAvailable

    /**
     * Writes a MOV into [output] from [video] and [wav]. Blocking; call from an IO dispatcher. The
     * caller owns [output] and closes it after this returns.
     */
    fun remux(context: Context, video: Uri, wav: Uri, output: ParcelFileDescriptor): Result {
        check(MovAudioMuxerNative.isAvailable) { "The lossless MOV muxer library did not load." }
        val audio = openWav(context, wav)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, video, null)
            val track = findVideoTrack(extractor)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME)
            check(mime == VIDEO_MIME_HEVC) { "The lossless remux needs HEVC video, not $mime." }
            val width = format.getInteger(MediaFormat.KEY_WIDTH)
            val height = format.getInteger(MediaFormat.KEY_HEIGHT)
            val rotation = if (format.containsKey(MediaFormat.KEY_ROTATION)) format.getInteger(MediaFormat.KEY_ROTATION) else 0
            val config = hevcConfiguration(format)
            extractor.selectTrack(track)
            val handle = MovAudioMuxerNative.nativeOpen(
                output.fd, config, width, height, rotation, audio.header.sampleRate, audio.header.channels,
            )
            check(handle != 0L) { "The lossless MOV muxer did not open." }
            try {
                val videoFrames = writeVideo(extractor, handle)
                val audioFrames = writeAudio(audio, handle)
                check(MovAudioMuxerNative.nativeClose(handle)) { "The lossless MOV muxer did not close cleanly." }
                return Result(videoFrames, audioFrames)
            } catch (failure: Throwable) {
                runCatching { MovAudioMuxerNative.nativeClose(handle) }
                throw failure
            }
        } finally {
            extractor.release()
            audio.stream.close()
        }
    }

    private fun findVideoTrack(extractor: MediaExtractor): Int {
        for (index in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)
            if (mime?.startsWith("video/") == true) return index
        }
        error("The take has no video track to merge audio into.")
    }

    @Suppress("LoopWithTooManyJumpStatements")
    private fun writeVideo(extractor: MediaExtractor, handle: Long): Int {
        var frames = 0
        while (true) {
            val size = extractor.sampleSize.toInt()
            if (size <= 0) break
            val direct = ByteBuffer.allocateDirect(size)
            val read = extractor.readSampleData(direct, 0)
            if (read <= 0) break
            val sample = ByteArray(read)
            direct.get(sample, 0, read)
            val keyframe = extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
            check(MovAudioMuxerNative.nativeWriteVideo(handle, sample, extractor.sampleTime, keyframe)) {
                "The lossless MOV muxer refused a video sample."
            }
            frames++
            if (!extractor.advance()) break
        }
        check(frames > 0) { "The take has no video samples." }
        return frames
    }

    @Suppress("LoopWithTooManyJumpStatements")
    private fun writeAudio(audio: OpenedWav, handle: Long): Long {
        val header = audio.header
        val bytesPerFrame = header.channels * header.bitsPerSample / 8
        val chunkFrames = 48_000
        var remaining = header.dataBytes
        var frames = 0L
        val input = audio.stream
        while (remaining > 0) {
            val wanted = minOf(remaining, (chunkFrames.toLong() * bytesPerFrame)).toInt()
            val raw = readAtMost(input, wanted)
            if (raw.isEmpty()) break
            remaining -= raw.size
            val usable = raw.size / bytesPerFrame * bytesPerFrame
            if (usable == 0) break
            val pcm = pcm24le(raw, usable, header)
            val count = usable / bytesPerFrame
            check(MovAudioMuxerNative.nativeWriteAudio(handle, pcm, count)) {
                "The lossless MOV muxer refused an audio chunk."
            }
            frames += count
        }
        return frames
    }

    /** Re-frames 16 or 24-bit little-endian PCM as 24-bit little-endian; 24-bit is copied. */
    private fun pcm24le(raw: ByteArray, length: Int, header: WavHeader): ByteArray {
        if (header.bitsPerSample == 24) return if (raw.size == length) raw else raw.copyOf(length)
        val out = ByteArray(length / 2 * 3)
        var source = 0
        var target = 0
        while (source + 1 < length) {
            val low = raw[source].toInt() and 0xFF
            val high = raw[source + 1].toInt()
            out[target] = 0
            out[target + 1] = low.toByte()
            out[target + 2] = high.toByte()
            source += 2
            target += 3
        }
        return out
    }

    private fun hevcConfiguration(format: MediaFormat): ByteArray {
        val csds = listOf("csd-0", "csd-1", "csd-2").mapNotNull { key ->
            format.getByteBuffer(key)?.let { buffer ->
                ByteArray(buffer.remaining()).also { buffer.get(it) }
            }
        }
        csds.firstOrNull()?.let { first ->
            if (first.isNotEmpty() && first[0].toInt() == 1) return first
        }
        val nals = csds.flatMap(::splitAnnexB)
        val vps = nals.firstOrNull { nalType(it) == 32 } ?: error("The video track has no VPS.")
        val sps = nals.firstOrNull { nalType(it) == 33 } ?: error("The video track has no SPS.")
        val pps = nals.firstOrNull { nalType(it) == 34 } ?: error("The video track has no PPS.")
        return MovAudioMuxerNative.nativeBuildHvcC(vps, sps, pps)
            ?: error("The HEVC configuration record could not be built.")
    }

    private fun nalType(nal: ByteArray): Int = if (nal.isEmpty()) -1 else (nal[0].toInt() shr 1) and 0x3F

    private fun splitAnnexB(data: ByteArray): List<ByteArray> {
        val out = mutableListOf<ByteArray>()
        var index = 0
        while (index < data.size) {
            val startCode = startCodeLength(data, index)
            if (startCode == 0) break
            val payload = index + startCode
            var next = payload
            while (next < data.size && startCodeLength(data, next) == 0) next++
            if (next > payload) out += data.copyOfRange(payload, next)
            index = next
        }
        return out
    }

    private fun startCodeLength(data: ByteArray, at: Int): Int = when {
        at + 4 <= data.size && data[at] == 0.toByte() && data[at + 1] == 0.toByte() &&
            data[at + 2] == 0.toByte() && data[at + 3] == 1.toByte() -> 4
        at + 3 <= data.size && data[at] == 0.toByte() && data[at + 1] == 0.toByte() && data[at + 2] == 1.toByte() -> 3
        else -> 0
    }

    private class WavHeader(
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val dataBytes: Long,
    )

    private class OpenedWav(val stream: InputStream, val header: WavHeader)

    private fun openWav(context: Context, uri: Uri): OpenedWav {
        val stream = context.contentResolver.openInputStream(uri) ?: error("The audio sidecar could not be opened.")
        try {
            check(readAscii(stream, 4) == "RIFF") { "The audio sidecar is not a RIFF file." }
            skipFully(stream, 4)
            check(readAscii(stream, 4) == "WAVE") { "The audio sidecar is not a WAVE file." }
            var format: WavHeader? = null
            while (true) {
                val id = readAscii(stream, 4)
                val size = readU32(stream)
                when (id) {
                    "fmt " -> {
                        check(size >= 16) { "The WAVE format chunk is too short." }
                        val kind = readU16(stream)
                        val channels = readU16(stream)
                        val rate = readU32(stream).toInt()
                        skipFully(stream, 6)
                        val bits = readU16(stream)
                        skipFully(stream, size - 16)
                        check(kind == 1) { "Only plain PCM audio can be merged losslessly." }
                        format = WavHeader(rate, channels, bits, 0)
                    }
                    "data" -> {
                        val header = format ?: error("The WAVE data chunk came before its format.")
                        return OpenedWav(stream, WavHeader(header.sampleRate, header.channels, header.bitsPerSample, size.toLong()))
                    }
                    else -> skipFully(stream, size)
                }
            }
        } catch (failure: Throwable) {
            runCatching { stream.close() }
            throw failure
        }
    }

    private fun readAscii(stream: InputStream, count: Int): String =
        String(readExact(stream, count), Charsets.US_ASCII)

    private fun readU16(stream: InputStream): Int {
        val bytes = readExact(stream, 2)
        return (bytes[0].toInt() and 0xFF) or ((bytes[1].toInt() and 0xFF) shl 8)
    }

    private fun readU32(stream: InputStream): Long {
        val bytes = readExact(stream, 4)
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
    }

    private fun readExact(stream: InputStream, count: Int): ByteArray {
        val out = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = stream.read(out, offset, count - offset)
            if (read < 0) throw EOFException("The WAVE header ended early.")
            offset += read
        }
        return out
    }

    private fun readAtMost(stream: InputStream, count: Int): ByteArray {
        val out = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = stream.read(out, offset, count - offset)
            if (read < 0) break
            offset += read
        }
        return if (offset == count) out else out.copyOf(offset)
    }

    private fun skipFully(stream: InputStream, count: Long) {
        var remaining = count
        while (remaining > 0) {
            val skipped = stream.skip(remaining)
            if (skipped <= 0) {
                if (stream.read() < 0) throw EOFException("The WAVE header ended early.")
                remaining--
            } else {
                remaining -= skipped
            }
        }
    }
}
