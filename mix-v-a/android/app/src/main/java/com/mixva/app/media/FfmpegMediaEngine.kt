package com.mixva.app.media

import android.content.Context
import android.media.MediaMetadataRetriever
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.ReturnCode
import com.mixva.app.domain.export.RetryClassifier
import com.mixva.app.domain.media.MediaPort
import com.mixva.app.domain.media.MediaResult
import com.mixva.app.domain.media.ProbeInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume

class FfmpegMediaEngine(@Suppress("unused") private val context: Context) : MediaPort {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override suspend fun run(args: List<String>, durationMs: Long, onProgress: suspend (Int) -> Unit): MediaResult =
        try {
        suspendCancellableCoroutine { cont ->
            val session = FFmpegKit.executeWithArgumentsAsync(args.toTypedArray(), { s ->
                val code = s.returnCode
                if (ReturnCode.isSuccess(code)) {
                    scope.launch { onProgress(100) }
                    if (cont.isActive) cont.resume(MediaResult(true))
                } else {
                    val msg = s.failStackTrace ?: s.output ?: "ffmpeg failed"
                    if (cont.isActive) cont.resume(MediaResult(false, msg, RetryClassifier.isRetryable(msg)))
                }
            }, { _ -> }, { stat ->
                val pct = if (durationMs > 0) (stat.time * 100.0 / durationMs).coerceIn(0.0, 99.0).toInt() else 0
                if (cont.isActive) scope.launch { onProgress(pct) }
            })
            cont.invokeOnCancellation { runCatching { FFmpegKit.cancel(session.sessionId) } }
        }
        } catch (t: Throwable) {
            MediaResult(false, "FFmpegKit 不可用：${t.message ?: t.javaClass.simpleName}", retryable = false)
        }

    override suspend fun probe(path: String): ProbeInfo? = try { suspendCancellableCoroutine { cont ->
        if (!File(path).exists() && !path.startsWith("content:")) {
            if (cont.isActive) cont.resume(null)
            return@suspendCancellableCoroutine
        }
        FFprobeKit.getMediaInformationAsync(path) { session ->
            val info = session.mediaInformation
            val duration = info?.duration?.toDoubleOrNull()?.let { (it * 1000).toLong() } ?: 0L
            val hasAudio = info?.streams?.any { it.type == "audio" } == true
            val result = if (info == null) fallbackProbe(path) else ProbeInfo(duration, hasAudio && duration > 0)
            if (cont.isActive) cont.resume(result)
        }
    } } catch (t: Throwable) {
        fallbackProbe(path)
    }

    private fun fallbackProbe(path: String): ProbeInfo? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val hasAudio = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
            if (ms > 0) ProbeInfo(ms, hasAudio) else null
        } catch (e: Exception) {
            null
        } finally {
            retriever.release()
        }
    }
}
