package com.mixva.app.storage

import android.content.Context
import android.net.Uri
import com.mixva.app.data.repo.FileStore
import java.io.File

class FileStoreImpl(private val context: Context) : FileStore {
    override fun delete(path: String): Boolean = runCatching {
        if (path.startsWith("content:")) context.contentResolver.delete(Uri.parse(path), null, null) > 0
        else File(path).delete()
    }.getOrDefault(false)
}
