package com.mixva.app.domain.media

interface PcmPort {
    /** 解码 [startMs, endMs) 为 16kHz 单声道 16-bit PCM。 */
    suspend fun extract(path: String, startMs: Long, endMs: Long): ShortArray?
    suspend fun hasAudio(path: String): Boolean
}
