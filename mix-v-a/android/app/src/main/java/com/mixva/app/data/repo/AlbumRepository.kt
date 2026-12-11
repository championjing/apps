package com.mixva.app.data.repo
data class AlbumEntry(val uri: String, val displayName: String)
interface AlbumRepository {
    suspend fun findCompleted(displayName: String, relativePath: String): AlbumEntry?
    suspend fun purgeStalePending(displayName: String, relativePath: String, now: Long)
    suspend fun insert(displayName: String, relativePath: String, localPath: String): AlbumEntry
    suspend fun delete(uri: String)
}
