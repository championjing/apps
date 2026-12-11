package com.mixva.app.domain.emitter

data class EmitterFile(val name: String, val uri: String, val sizeBytes: Long)
data class EmitterStats(val fileCount: Int, val usedBytes: Long)

interface EmitterRepository {
    /** 返回 null 表示未连接/不可读。 */
    suspend fun list(treeUri: String): List<EmitterFile>?
    suspend fun delete(uri: String): Boolean
    suspend fun stats(treeUri: String): EmitterStats?
}
