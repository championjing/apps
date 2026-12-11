package com.mixva.app.data.repo
class FakeAlbumRepository : AlbumRepository {
    val entries = mutableMapOf<String, AlbumEntry>()
    var failNextInsert = false
    override suspend fun findCompleted(displayName: String, relativePath: String) = entries[displayName]
    override suspend fun purgeStalePending(displayName: String, relativePath: String, now: Long) {}
    override suspend fun insert(displayName: String, relativePath: String, localPath: String): AlbumEntry {
        if (failNextInsert) { failNextInsert = false; throw java.io.IOException("disk full") }
        return AlbumEntry("content://album/$displayName", displayName).also { entries[displayName] = it }
    }
    override suspend fun delete(uri: String) { entries.remove(uri.substringAfterLast('/')) }
}
