package com.mixva.app.storage

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

interface PathResolver {
    suspend fun videoPath(uri: String): String?
    suspend fun cacheMicPath(uri: String?): String?
}

class SafPathResolver(private val context: Context, private val cacheDir: File) : PathResolver {
    override suspend fun videoPath(uri: String): String? = copyToCache(uri, "video")
    override suspend fun cacheMicPath(uri: String?): String? = uri?.let { copyToCache(it, "mic") }

    private suspend fun copyToCache(uri: String, prefix: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val out = File(cacheDir, "${prefix}_${System.nanoTime()}")
            context.contentResolver.openInputStream(Uri.parse(uri))?.use { input ->
                out.outputStream().use { input.copyTo(it) }
            } ?: return@runCatching null
            out.absolutePath
        }.getOrNull()
    }
}
