/* SPDX-License-Identifier: Apache-2.0 */
/* Copyright 2026 OpenCineCam contributors */

package com.librestatic.opencinecam.media.mux

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

/** A finished AAC-LC stream to add to an MP4. */
class Mp4AacTrack(
    val sampleRateHz: Int,
    val channels: Int,
    /** The AudioSpecificConfig the encoder produced (csd-0). */
    val audioSpecificConfig: ByteArray,
    val bitrateBps: Int,
    /** PCM frames at the start of the stream that are encoder delay, not sound. */
    val primingFrames: Int,
    /** PCM frames of real sound after the priming. */
    val validFrames: Long,
    /** Where the first valid PCM frame sits on the file's timeline, microseconds; negative when the audio started before the video. */
    val startOffsetUs: Long,
)

/** A finished uncompressed PCM stream to add to an MP4, as an `ipcm` track (ISO/IEC 23003-5). */
class Mp4PcmTrack(
    val sampleRateHz: Int,
    val channels: Int,
    /** Bits per stored sample: 24 or 16. */
    val sampleSize: Int,
    /** Where the first PCM frame sits on the file's timeline, microseconds; negative when the audio started before the video. */
    val startOffsetUs: Long,
)

/**
 * Adds an audio track to a video-only MP4 in place, without copying the video: AAC-LC (`mp4a`), or uncompressed little-endian
 * PCM (`ipcm`, [Mp4PcmTrack]).
 *
 * The audio goes into a new `mdat` at the end of the file and a new `moov` follows it; only then is the old `moov` retyped to
 * `free`. The file is a valid MP4 with the old `moov` until that four-byte write, and a valid MP4 with the new one after it.
 * Not thread-safe.
 */
class Mp4AudioAppender private constructor(
    private val target: Mp4AppendedMdat,
) : AutoCloseable {
    private val movie: Mp4Movie get() = target.movie
    private var unitSizes = IntArray(1024)
    private var blockFrames = IntArray(1024)
    private var unitCount = 0
    private var largestUnit = 0

    /** AAC units and PCM blocks cannot mix; set on the first write, checked by both [finish] overloads. */
    private var pcm = false

    companion object {
        private const val FRAMES_PER_UNIT = 1024
        private const val UNITS_PER_CHUNK = 32
        private const val MAX_UNIT_BYTES_PER_CHANNEL = 8 * 1024
        private const val MAX_PCM_BYTES_PER_SAMPLE = 3

        /** Units are checked against this before the channel count is known, and against the real count in [finish]. */
        private const val MAX_CHANNELS = 8

        /** Reads the file's structure and starts a new `mdat` at its end. Throws [Mp4FormatException] and changes nothing when the file cannot take a track. */
        fun begin(file: Mp4Bytes): Mp4AudioAppender {
            val originalSize = file.size()
            val movie = readMovieForAppend(file)
            // Other tracks, such as camera motion metadata, are carried over unchanged.
            if (movie.tracks.any { it.handlerType == "soun" }) throw Mp4FormatException("has-audio-track")
            if (movie.tracks.none { it.handlerType == "vide" }) throw Mp4FormatException("no-video-track")
            return Mp4AudioAppender(Mp4AppendedMdat(file, movie, originalSize))
        }

        /** An MPEG-4 descriptor length in its minimal form: one byte under 128, otherwise 7-bit groups with the high bit on all but the last. */
        internal fun encodeDescriptorLength(length: Int): ByteArray {
            require(length in 0..0x0FFFFFFF) { "Descriptor length $length out of range" }
            if (length < 128) return byteArrayOf(length.toByte())
            val groups = ArrayList<Int>()
            var rest = length
            while (rest > 0) {
                groups.add(rest and 0x7F)
                rest = rest ushr 7
            }
            groups.reverse()
            return ByteArray(groups.size) { i -> (if (i < groups.size - 1) groups[i] or 0x80 else groups[i]).toByte() }
        }

        private fun descriptor(tag: Int, body: ByteArray): ByteArray = byteArrayOf(tag.toByte()) + encodeDescriptorLength(body.size) + body

        /** The `esds` payload after its version and flags: ES_Descriptor > DecoderConfigDescriptor > DecoderSpecificInfo, SLConfigDescriptor. */
        internal fun esDescriptor(track: Mp4AacTrack): ByteArray {
            val bufferSize = 768 * track.channels
            val bitrate = track.bitrateBps
            val config = byteArrayOf(
                0x40,
                // streamType 5 (audio), upstream 0, reserved 1.
                0x15,
                (bufferSize ushr 16).toByte(), (bufferSize ushr 8).toByte(), bufferSize.toByte(),
                (bitrate ushr 24).toByte(), (bitrate ushr 16).toByte(), (bitrate ushr 8).toByte(), bitrate.toByte(),
                (bitrate ushr 24).toByte(), (bitrate ushr 16).toByte(), (bitrate ushr 8).toByte(), bitrate.toByte(),
            )
            val decoderConfig = descriptor(0x04, config + descriptor(0x05, track.audioSpecificConfig))
            val slConfig = descriptor(0x06, byteArrayOf(0x02))
            return descriptor(0x03, byteArrayOf(0, 0, 0) + decoderConfig + slConfig)
        }
    }

    /** Appends one AAC access unit (1024 PCM frames each). */
    fun writeAccessUnit(data: ByteBuffer) {
        target.checkOpen()
        check(unitCount == 0 || !pcm) { "AAC access units cannot follow PCM blocks" }
        val size = data.remaining()
        if (size == 0 || size > MAX_UNIT_BYTES_PER_CHANNEL * MAX_CHANNELS) throw Mp4FormatException("access-unit-size", "an access unit of $size bytes")
        target.append(data)
        if (unitCount == unitSizes.size) unitSizes = unitSizes.copyOf(unitCount * 2)
        unitSizes[unitCount++] = size
        if (size > largestUnit) largestUnit = size
    }

    /** Appends [frames] PCM frames as one sample: every block but the last carries [FRAMES_PER_UNIT] frames. */
    fun writePcmBlock(data: ByteBuffer, frames: Int) {
        target.checkOpen()
        check(unitCount == 0 || pcm) { "PCM blocks cannot follow AAC access units" }
        val size = data.remaining()
        if (frames !in 1..FRAMES_PER_UNIT) throw Mp4FormatException("pcm-block-frames", "a block of $frames frames")
        if (size == 0 || size % frames != 0 || size / frames > MAX_CHANNELS * MAX_PCM_BYTES_PER_SAMPLE) {
            throw Mp4FormatException("pcm-block-size", "a block of $size bytes for $frames frames")
        }
        pcm = true
        target.append(data)
        if (unitCount == unitSizes.size) {
            unitSizes = unitSizes.copyOf(unitCount * 2)
            blockFrames = blockFrames.copyOf(unitCount * 2)
        }
        unitSizes[unitCount] = size
        blockFrames[unitCount] = frames
        unitCount++
        if (size > largestUnit) largestUnit = size
    }

    /** Seals the `mdat`, writes the new `moov`, syncs, then retypes the old `moov` to `free` and syncs again. */
    fun finish(track: Mp4AacTrack) {
        target.checkOpen()
        if (unitCount == 0) throw Mp4FormatException("no-audio", "no access units were written")
        check(!pcm) { "PCM blocks were written" }
        require(track.sampleRateHz > 0) { "Sample rate ${track.sampleRateHz}" }
        require(track.channels in 1..MAX_CHANNELS) { "Channel count ${track.channels}" }
        require(track.primingFrames >= 0) { "Priming frames ${track.primingFrames}" }
        if (largestUnit > MAX_UNIT_BYTES_PER_CHANNEL * track.channels) {
            throw Mp4FormatException("access-unit-size", "an access unit of $largestUnit bytes for ${track.channels} channels")
        }
        val edits = audioEdits(track.sampleRateHz, track.primingFrames, track.validFrames, track.startOffsetUs)
        target.commit(
            buildMovie(track.sampleRateHz.toLong(), edits, unitCount.toLong() * FRAMES_PER_UNIT, aacSampleDescription(track)),
        )
    }

    /** Seals the `mdat` with the PCM blocks written so far as an `ipcm` track. */
    fun finish(track: Mp4PcmTrack) {
        target.checkOpen()
        if (unitCount == 0 || !pcm) throw Mp4FormatException("no-audio", "no PCM blocks were written")
        require(track.sampleRateHz > 0) { "Sample rate ${track.sampleRateHz}" }
        require(track.channels in 1..MAX_CHANNELS) { "Channel count ${track.channels}" }
        require(track.sampleSize == 16 || track.sampleSize == 24) { "Sample size ${track.sampleSize}" }
        val bytesPerFrame = track.channels * (track.sampleSize / 8)
        for (i in 0 until unitCount) {
            if (unitSizes[i] != blockFrames[i] * bytesPerFrame) {
                throw Mp4FormatException("pcm-block-size", "a block of ${unitSizes[i]} bytes for ${blockFrames[i]} frames")
            }
        }
        val totalFrames = (0 until unitCount).sumOf { blockFrames[it].toLong() }
        val edits = audioEdits(track.sampleRateHz, 0, totalFrames, track.startOffsetUs)
        target.commit(buildMovie(track.sampleRateHz.toLong(), edits, totalFrames, pcmSampleDescription(track)))
    }

    /**
     * Before [finish]: leaves the file as it was read (the old moov is still the file's moov). Idempotent; a no-op after finish.
     *
     * Bytes already appended stay, since [Mp4Bytes] cannot truncate: the new `mdat` header is rewritten to run to the end of the
     * file, so it also swallows a new `moov` written before a failed (and undone) retype, and the file ends on a box boundary. Best effort:
     * I/O failures here are swallowed.
     */
    override fun close() = target.close()

    private fun audioEdits(rateHz: Int, primingFrames: Int, validFrames: Long, startOffsetUs: Long): List<Mp4Edit> {
        val movieTimescale = movie.header.timescale
        val rate = rateHz.toLong()
        // A stream cannot present more than its units hold.
        val valid = minOf(validFrames, unitCount.toLong() * FRAMES_PER_UNIT - primingFrames)
        if (valid <= 0) throw Mp4FormatException("no-audio", "no valid frames after the priming")
        val edits = ArrayList<Mp4Edit>()
        if (startOffsetUs >= 0) {
            val empty = rescale(startOffsetUs, 1_000_000, movieTimescale)
            if (empty > 0) edits += Mp4Edit(empty, -1)
            edits += Mp4Edit(rescale(valid, rate, movieTimescale), primingFrames.toLong())
        } else {
            val skipped = -rescale(startOffsetUs, 1_000_000, rate)
            val remaining = valid - skipped
            if (remaining <= 0) throw Mp4FormatException("audio-before-video", "the audio ends $startOffsetUs µs before the video starts")
            edits += Mp4Edit(rescale(remaining, rate, movieTimescale), primingFrames + skipped)
        }
        val videoDuration = movie.tracks.filter { it.handlerType == "vide" }.maxOf { it.duration }
        val end = edits.sumOf { it.segmentDuration }
        if (videoDuration > 0 && end > videoDuration) {
            val last = edits.last()
            last.segmentDuration -= end - videoDuration
            if (last.segmentDuration <= 0) throw Mp4FormatException("audio-after-video", "the audio starts after the video ends")
        }
        return edits
    }

    private fun buildMovie(
        timescale: Long,
        edits: List<Mp4Edit>,
        mediaDuration: Long,
        sampleDescription: Mp4BoxWriter.() -> Unit,
    ): ByteArray {
        val trackId = target.newTrackId()
        val presentation = edits.sumOf { it.segmentDuration }
        return target.buildMovie(trackId, presentation, unitCount * 4) {
            audioTrak(trackId, timescale, edits, mediaDuration, sampleDescription)
        }
    }

    private fun Mp4BoxWriter.audioTrak(
        trackId: Long,
        timescale: Long,
        edits: List<Mp4Edit>,
        mediaDuration: Long,
        sampleDescription: Mp4BoxWriter.() -> Unit,
    ) {
        val presentation = edits.sumOf { it.segmentDuration }
        val creation = movie.header.creationTime
        val modification = movie.header.modificationTime
        val timesFit = creation in 0..U32_MAX && modification in 0..U32_MAX
        box("trak") {
            val tkhdVersion = if (timesFit && presentation <= U32_MAX) 0 else 1
            fullBox("tkhd", tkhdVersion, 0x000007) {
                writeTimes(tkhdVersion, creation, modification)
                u32(trackId)
                u32(0)
                if (tkhdVersion == 1) u64(presentation) else u32(presentation)
                u32(0)
                u32(0)
                u16(0) // layer
                u16(0) // alternate_group
                u16(0x0100) // volume 1.0
                u16(0)
                writeIdentityMatrix()
                u32(0) // width
                u32(0) // height
            }
            writeEditList(edits)
            box("mdia") {
                val mdhdVersion = if (timesFit && mediaDuration <= U32_MAX) 0 else 1
                fullBox("mdhd", mdhdVersion, 0) {
                    writeTimes(mdhdVersion, creation, modification)
                    u32(timescale)
                    if (mdhdVersion == 1) u64(mediaDuration) else u32(mediaDuration)
                    u16(0x55C4) // 'und'
                    u16(0)
                }
                fullBox("hdlr", 0, 0) {
                    u32(0)
                    fourcc("soun")
                    u32(0)
                    u32(0)
                    u32(0)
                    bytes("SoundHandler\u0000".toByteArray(StandardCharsets.US_ASCII))
                }
                box("minf") {
                    fullBox("smhd", 0, 0) {
                        u16(0) // balance
                        u16(0)
                    }
                    writeSelfContainedDataInformation()
                    box("stbl") { sampleTable(sampleDescription) }
                }
            }
        }
    }

    /** An `mp4a` sample entry with its `esds`. */
    private fun aacSampleDescription(track: Mp4AacTrack): Mp4BoxWriter.() -> Unit = {
        fullBox("stsd", 0, 0) {
            u32(1)
            box("mp4a") {
                bytes(ByteArray(6))
                u16(1) // data_reference_index
                u32(0)
                u32(0)
                u16(track.channels)
                u16(16)
                u16(0)
                u16(0)
                u32(if (track.sampleRateHz > 0xFFFF) 0L else track.sampleRateHz.toLong() shl 16)
                fullBox("esds", 0, 0) { bytes(esDescriptor(track)) }
            }
        }
    }

    /** An `ipcm` sample entry (ISO/IEC 23003-5): AudioSampleEntry version 1 with the plain sample rate, and its `pcmC`. */
    private fun pcmSampleDescription(track: Mp4PcmTrack): Mp4BoxWriter.() -> Unit = {
        fullBox("stsd", 0, 0) {
            u32(1)
            box("ipcm") {
                bytes(ByteArray(6))
                u16(1) // data_reference_index
                u32(0)
                u32(0)
                u16(1) // AudioSampleEntry version
                u16(0) // revision
                u32(0) // vendor
                u32(track.channels)
                u32(track.sampleSize)
                u32(track.sampleRateHz)
                fullBox("pcmC", 0, 0) {
                    u8(track.sampleSize)
                    u24(0)
                    u8(1) // little-endian samples
                }
            }
        }
    }

    private fun Mp4BoxWriter.sampleTable(sampleDescription: Mp4BoxWriter.() -> Unit) {
        sampleDescription()
        writeStts()
        writeSampleToChunk(unitCount, UNITS_PER_CHUNK)
        fullBox("stsz", 0, 0) {
            u32(0)
            u32(unitCount)
            for (i in 0 until unitCount) u32(unitSizes[i])
        }
        val chunkCount = (unitCount + UNITS_PER_CHUNK - 1) / UNITS_PER_CHUNK
        val offsets = LongArray(chunkCount)
        var position = target.payloadOffset
        for (i in 0 until unitCount) {
            if (i % UNITS_PER_CHUNK == 0) offsets[i / UNITS_PER_CHUNK] = position
            position += unitSizes[i]
        }
        writeChunkOffsets(offsets)
    }

    /** `stts`: one run of [FRAMES_PER_UNIT] frames for AAC, the blocks' frames run-length compressed for PCM. */
    private fun Mp4BoxWriter.writeStts() {
        if (!pcm) {
            fullBox("stts", 0, 0) {
                u32(1)
                u32(unitCount)
                u32(FRAMES_PER_UNIT)
            }
            return
        }
        val runs = ArrayList<IntArray>() // [count, frames]
        for (i in 0 until unitCount) {
            val frames = blockFrames[i]
            val last = runs.lastOrNull()
            if (last != null && last[1] == frames) last[0]++ else runs += intArrayOf(1, frames)
        }
        fullBox("stts", 0, 0) {
            u32(runs.size)
            for (run in runs) {
                u32(run[0])
                u32(run[1])
            }
        }
    }
}
