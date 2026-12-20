package com.mixva.app.media

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import com.mixva.app.domain.match.TimestampParser
import com.mixva.app.domain.model.WavCandidate
import kotlin.math.abs

class WavScanner(private val context: Context) {

    fun scanExternal(parser: TimestampParser): List<WavCandidate> {
        val out = ArrayList<WavCandidate>()
        val seen = HashSet<String>()
        val volumes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { MediaStore.getExternalVolumeNames(context) }
                .getOrElse { setOf(MediaStore.VOLUME_EXTERNAL) }
        } else setOf(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DISPLAY_NAME)
        val selection = "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ?"
        val args = arrayOf("%.wav")
        for (volume in volumes) {
            val collections = listOf(
                MediaStore.Audio.Media.getContentUri(volume),
                MediaStore.Files.getContentUri(volume)
            )
            for (collection in collections) {
                runCatching {
                    context.contentResolver.query(
                        collection, projection, selection, args,
                        "${MediaStore.Files.FileColumns.DATE_ADDED} DESC"
                    )?.use { c ->
                        val idCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                        val nameCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                        while (c.moveToNext() && out.size < 500) {
                            val name = c.getString(nameCol) ?: continue
                            if (!name.endsWith(".wav", true)) continue
                            val key = name.lowercase(java.util.Locale.ROOT)
                            if (!seen.add(key)) continue
                            val uri = ContentUris.withAppendedId(collection, c.getLong(idCol)).toString()
                            out += WavCandidate(name, uri, parser.parse(name))
                        }
                    }
                }
            }
        }
        return sortCandidates(out, null)
    }

    fun scanFolder(treeUri: Uri, parser: TimestampParser, baseMs: Long?): List<WavCandidate> {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return emptyList()
        val out = ArrayList<WavCandidate>()
        val queue = ArrayDeque<DocumentFile>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 3000) {
            val dir = queue.removeFirst()
            visited++
            val children = runCatching { dir.listFiles() }.getOrNull() ?: continue
            for (f in children) {
                if (f.isDirectory) {
                    if (!f.name.orEmpty().startsWith(".")) queue.add(f)
                    continue
                }
                val name = f.name ?: continue
                if (!name.endsWith(".wav", true)) continue
                out += WavCandidate(name, f.uri.toString(), parser.parse(name))
            }
        }
        return sortCandidates(out, baseMs).take(200)
    }

    private fun sortCandidates(list: List<WavCandidate>, baseMs: Long?): List<WavCandidate> {
        val byStart = compareBy<WavCandidate> { it.timestampMs == null }
        return if (baseMs == null) {
            list.sortedWith(byStart.thenByDescending { it.timestampMs ?: 0L })
        } else {
            list.sortedWith(byStart.thenBy { abs((it.timestampMs ?: Long.MAX_VALUE) - baseMs) })
        }
    }
}
