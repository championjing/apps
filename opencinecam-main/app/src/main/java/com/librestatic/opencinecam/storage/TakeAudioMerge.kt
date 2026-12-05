/* SPDX-License-Identifier: Apache-2.0 */
/* Copyright 2026 OpenCineCam contributors */

package com.librestatic.opencinecam.storage

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.librestatic.opencinecam.media.video.LosslessMovMuxer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Merges a video take with its lossless WAV sidecar into a new MOV that carries both: the encoded
 * video is copied unchanged and the audio stays 24-bit PCM (`in24`), so nothing is re-encoded. The
 * original take and its sidecar are left untouched.
 */
internal object TakeAudioMerge {
    enum class Refusal { NO_WAV, UNSUPPORTED_VIDEO, MUXER_UNAVAILABLE, WRITE_FAILED }

    sealed interface Outcome {
        data class Merged(val uri: Uri, val displayName: String, val videoFrames: Int, val audioFrames: Long) : Outcome
        data class Refused(val reason: Refusal, val detail: String? = null) : Outcome
    }

    /** The take's lossless WAV sidecar, or null when it has none (or it is not a plain PCM WAV). */
    fun wavOf(take: LocalMediaTake): LocalMediaArtifact? = take.originals.firstOrNull { artifact ->
        artifact.mimeType in WAV_MIME_TYPES && artifact.name.endsWith(".wav", ignoreCase = true)
    }

    private val WAV_MIME_TYPES = setOf("audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave")

    /** True when the take can offer "merge audio": a phone video with a WAV sidecar and the native muxer. */
    fun availableFor(take: LocalMediaTake): Boolean =
        take.kind == LocalMediaKind.VIDEO && !isDriveUri(take.primary.uri) && wavOf(take) != null && LosslessMovMuxer.isAvailable()

    /** True when [take] is a phone video the merge can read (regardless of the muxer library). */
    fun mergeable(take: LocalMediaTake): Boolean =
        take.kind == LocalMediaKind.VIDEO && !isDriveUri(take.primary.uri) && wavOf(take) != null

    suspend fun merge(context: Context, take: LocalMediaTake): Outcome = withContext(Dispatchers.IO) {
        val wav = wavOf(take) ?: return@withContext Outcome.Refused(Refusal.NO_WAV)
        publish(context, Uri.parse(take.primary.uri), take.primary.name, Uri.parse(wav.uri), take.primary.modifiedSeconds)
    }

    /**
     * Writes `<video stem>_with_audio.mov` beside [videoUri] and returns the published MediaStore row.
     * [modifiedSeconds] seeds the new row's date so the gallery orders it by when the take was shot.
     */
    suspend fun publish(context: Context, videoUri: Uri, videoName: String, wavUri: Uri,
        modifiedSeconds: Long = 0L): Outcome = withContext(Dispatchers.IO) {
        if (!LosslessMovMuxer.isAvailable()) return@withContext Outcome.Refused(Refusal.MUXER_UNAVAILABLE)
        val resolver = context.contentResolver
        val (relativePath, displayName) = sourceLocation(resolver, videoUri) ?: ("DCIM/OpenCineCam/" to videoName)
        val outputName = outputName(displayName)
        val row = createRow(resolver, outputName, relativePath, modifiedSeconds)
            ?: return@withContext Outcome.Refused(Refusal.WRITE_FAILED, "the gallery refused the new file")
        writeInto(resolver, row, outputName, context, videoUri, wavUri)
    }

    private fun createRow(resolver: android.content.ContentResolver, outputName: String,
        relativePath: String, modifiedSeconds: Long): Uri? = try {
        resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, outputName)
            put(MediaStore.MediaColumns.MIME_TYPE, OUTPUT_MIME)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            if (modifiedSeconds > 0) {
                put(MediaStore.MediaColumns.DATE_TAKEN, modifiedSeconds * 1000)
                put(MediaStore.MediaColumns.DATE_ADDED, modifiedSeconds)
            }
        })
    } catch (failure: Exception) {
        android.util.Log.w(LOG_TAG, "The merged take row could not be created", failure)
        null
    }

    @Suppress("LongParameterList")
    private fun writeInto(resolver: android.content.ContentResolver, row: Uri, outputName: String,
        context: Context, videoUri: Uri, wavUri: Uri): Outcome = try {
        val result = resolver.openFileDescriptor(row, "rw")?.use { descriptor ->
            LosslessMovMuxer.remux(context, videoUri, wavUri, descriptor)
        } ?: throw IOException("The new file could not be opened for writing.")
        val published = resolver.update(row, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        if (published != 1) throw IOException("The new file could not be published.")
        Outcome.Merged(row, outputName, result.videoFrames, result.audioFrames)
    } catch (failure: Exception) {
        android.util.Log.w(LOG_TAG, "The lossless merge failed; the partial row is removed", failure)
        runCatching { resolver.delete(row, null, null) }
        val unsupported = failure.message?.let { it.contains("HEVC") || it.contains("PCM") } == true
        Outcome.Refused(if (unsupported) Refusal.UNSUPPORTED_VIDEO else Refusal.WRITE_FAILED, failure.message)
    }

    private fun sourceLocation(resolver: android.content.ContentResolver, uri: Uri): Pair<String, String>? {
        val cursor = try {
            resolver.query(uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
        } catch (failure: Exception) {
            android.util.Log.w(LOG_TAG, "The take's location could not be read", failure)
            return null
        } ?: return null
        cursor.use {
            if (!it.moveToFirst()) return null
            val name = it.getString(1)?.takeIf(String::isNotBlank) ?: return null
            val path = it.getString(0)?.takeIf(String::isNotBlank) ?: "DCIM/OpenCineCam/"
            return path to name
        }
    }

    private fun outputName(name: String): String {
        val stem = if (name.substringAfterLast('.', "").isEmpty()) name else name.substringBeforeLast('.')
        return "${stem.ifEmpty { "take" }}_with_audio.mov"
    }

    const val OUTPUT_MIME = "video/quicktime"
    private const val LOG_TAG = "TakeAudioMerge"
}

/**
 * The automatic merge after a take: fire-and-forget off the main thread. A lost run costs only the
 * convenience; the gallery offers the same merge by hand.
 */
internal object TakeAudioMergeScheduler {
    private val scope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    fun schedule(context: Context, videoUri: Uri, videoName: String, wavUri: Uri, modifiedSeconds: Long = 0L) {
        scope.launch {
            when (val outcome = TakeAudioMerge.publish(context.applicationContext, videoUri, videoName, wavUri, modifiedSeconds)) {
                is TakeAudioMerge.Outcome.Merged ->
                    android.util.Log.i("TakeAudioMerge", "Merged ${outcome.displayName}: ${outcome.videoFrames} video frames, ${outcome.audioFrames} audio frames")
                is TakeAudioMerge.Outcome.Refused ->
                    android.util.Log.w("TakeAudioMerge", "The automatic merge was skipped: ${outcome.reason} ${outcome.detail.orEmpty()}")
            }
        }
    }
}
