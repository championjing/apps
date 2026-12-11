package com.mixva.app.domain.media

data class MediaResult(val ok: Boolean, val error: String? = null, val retryable: Boolean = false)
data class ProbeInfo(val durationMs: Long, val hasAudio: Boolean)

interface MediaPort {
    suspend fun run(args: List<String>, durationMs: Long = 0, onProgress: suspend (Int) -> Unit = {}): MediaResult
    suspend fun probe(path: String): ProbeInfo?
}
