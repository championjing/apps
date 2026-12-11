package com.mixva.app.media

import com.mixva.app.domain.media.MediaPort
import com.mixva.app.domain.media.PcmPort
import java.io.File
import java.util.Locale

class RawPcmExtractor(private val media: MediaPort, private val cacheDir: File) : PcmPort {
    override suspend fun hasAudio(path: String): Boolean = media.probe(path)?.hasAudio == true

    override suspend fun extract(path: String, startMs: Long, endMs: Long): ShortArray? {
        val out = File(cacheDir, "pcm_${System.nanoTime()}.raw")
        val args = mutableListOf("-y", "-ss", String.format(Locale.US, "%.3f", startMs / 1000.0), "-i", path,
            "-t", String.format(Locale.US, "%.3f", (endMs - startMs) / 1000.0),
            "-ac", "1", "-ar", "16000", "-f", "s16le", out.absolutePath)
        return try {
            val result = runCatching { media.run(args, endMs - startMs) }.getOrNull() ?: return null
            if (!result.ok) return null
            val bytes = out.readBytes()
            ShortArray(bytes.size / 2) { i ->
                ((bytes[i * 2].toInt() and 0xFF) or (bytes[i * 2 + 1].toInt() shl 8)).toShort()
            }
        } finally {
            out.delete()
        }
    }
}
