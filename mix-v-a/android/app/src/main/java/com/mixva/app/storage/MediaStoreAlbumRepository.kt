package com.mixva.app.storage

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import com.mixva.app.data.repo.AlbumEntry
import com.mixva.app.data.repo.AlbumRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

class MediaStoreAlbumRepository(private val resolver: ContentResolver) : AlbumRepository {
    private val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    override suspend fun findCompleted(displayName: String, relativePath: String): AlbumEntry? = withContext(Dispatchers.IO) {
        resolver.query(
            collection, arrayOf(MediaStore.Video.Media._ID),
            "${MediaStore.Video.Media.DISPLAY_NAME}=? AND ${MediaStore.Video.Media.RELATIVE_PATH}=?",
            arrayOf(displayName, "$relativePath/"), null
        )?.use { c ->
            if (c.moveToFirst()) AlbumEntry(ContentUris.withAppendedId(collection, c.getLong(0)).toString(), displayName) else null
        }
    }

    override suspend fun purgeStalePending(displayName: String, relativePath: String, now: Long) = withContext(Dispatchers.IO) {
        resolver.delete(
            collection,
            "${MediaStore.Video.Media.DISPLAY_NAME}=? AND ${MediaStore.Video.Media.RELATIVE_PATH}=? AND ${MediaStore.Video.Media.IS_PENDING}=1",
            arrayOf(displayName, "$relativePath/")
        )
        Unit
    }

    override suspend fun insert(displayName: String, relativePath: String, localPath: String): AlbumEntry = withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.RELATIVE_PATH, "$relativePath/")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("insert failed")
        try {
            resolver.openOutputStream(uri)!!.use { out -> File(localPath).inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        AlbumEntry(uri.toString(), displayName)
    }

    override suspend fun delete(uri: String) { withContext(Dispatchers.IO) {
        resolver.delete(Uri.parse(uri), null, null)
    } }
}
