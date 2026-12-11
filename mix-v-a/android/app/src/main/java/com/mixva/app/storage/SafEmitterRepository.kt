package com.mixva.app.storage

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.mixva.app.domain.emitter.EmitterFile
import com.mixva.app.domain.emitter.EmitterRepository
import com.mixva.app.domain.emitter.EmitterStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class SafEmitterRepository(private val context: Context) : EmitterRepository {
    override suspend fun list(treeUri: String): List<EmitterFile>? = withContext(Dispatchers.IO) {
        runCatching {
            val root = DocumentFile.fromTreeUri(context, Uri.parse(treeUri)) ?: return@runCatching null
            if (!root.isDirectory || !root.canRead()) return@runCatching null
            val out = mutableListOf<EmitterFile>()
            collect(root, out)
            out
        }.getOrNull()
    }

    override suspend fun delete(uri: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            DocumentFile.fromSingleUri(context, Uri.parse(uri))?.delete() == true
        }.getOrDefault(false)
    }

    override suspend fun stats(treeUri: String): EmitterStats? =
        list(treeUri)?.let { EmitterStats(it.size, it.sumOf { f -> f.sizeBytes }) }

    private fun collect(dir: DocumentFile, out: MutableList<EmitterFile>) {
        dir.listFiles().forEach { f ->
            if (f.isDirectory) collect(f, out)
            else out += EmitterFile(f.name ?: "", f.uri.toString(), f.length())
        }
    }
}
