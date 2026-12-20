package com.mixva.app.ui.util

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class VideoMeta(val durationMs: Long, val hasAudio: Boolean)

suspend fun probeVideoMeta(ctx: Context, uri: Uri): VideoMeta? = withContext(Dispatchers.IO) {
    val r = MediaMetadataRetriever()
    try {
        r.setDataSource(ctx, uri)
        val duration = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        val hasAudio = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
        if (duration <= 0) null else VideoMeta(duration, hasAudio)
    } catch (e: Exception) {
        null
    } finally {
        r.release()
    }
}
