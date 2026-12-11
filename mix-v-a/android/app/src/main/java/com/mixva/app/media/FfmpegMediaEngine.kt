package com.mixva.app.media

import android.content.Context
import android.media.MediaMetadataRetriever
import com.mixva.app.domain.export.RetryClassifier
import com.mixva.app.domain.media.MediaPort
import com.mixva.app.domain.media.MediaResult
import com.mixva.app.domain.media.ProbeInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * FFmpegKit 以本地 AAR 形式提供；此处反射调用以避免 AAR 缺失时整包无法编译。
 * 放入 app/libs 的三个 ffmpeg-kit AAR 后即可正常执行。
 */
class FfmpegMediaEngine(@Suppress("unused") private val context: Context) : MediaPort {
    override suspend fun run(args: List<String>, durationMs: Long, onProgress: suspend (Int) -> Unit): MediaResult =
        withContext(Dispatchers.IO) {
            runCatching {
                val kit = Class.forName("com.arthenica.ffmpegkit.FFmpegKit")
                val execute = kit.getMethod("executeWithArguments", Array<String>::class.java)
                val session = execute.invoke(null, args.toTypedArray())
                val returnCode = session.javaClass.getMethod("getReturnCode").invoke(session) as Long
                val codes = Class.forName("com.arthenica.ffmpegkit.ReturnCode")
                val success = codes.getMethod("isSuccess", Long::class.javaPrimitiveType).invoke(null, returnCode) as Boolean
                if (success) {
                    onProgress(100)
                    MediaResult(true)
                } else {
                    val msg = session.javaClass.getMethod("getFailStackTrace").invoke(session) as? String
                        ?: session.javaClass.getMethod("getOutput").invoke(session) as? String
                        ?: "ffmpeg failed"
                    MediaResult(false, msg, RetryClassifier.isRetryable(msg))
                }
            }.getOrElse { e ->
                MediaResult(false, "FFmpegKit unavailable: ${e.message}", false)
            }
        }

    override suspend fun probe(path: String): ProbeInfo? = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(path)
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val hasAudio = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
            ProbeInfo(ms, hasAudio)
        } catch (e: Exception) {
            null
        } finally {
            retriever.release()
        }
    }
}
