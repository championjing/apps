package com.mixva.app.domain.preview

import com.mixva.app.domain.media.MediaPort
import java.io.File

class PreviewUseCase(private val media: MediaPort, private val cacheDir: File) {
    suspend fun build(video: String, mic: String, offsetMs: Int, startMs: Long, seconds: Int = 12): PreviewClips? {
        val dir = File(cacheDir, "preview").apply { mkdirs() }
        val o = File(dir, "original.m4a").absolutePath
        val m = File(dir, "mic.m4a").absolutePath
        val x = File(dir, "mixed.m4a").absolutePath
        val micStart = (startMs - offsetMs).coerceAtLeast(0)
        if (!media.run(PreviewCommand.original(video, startMs, seconds, o)).ok) return null
        if (!media.run(PreviewCommand.mic(mic, micStart, seconds, m)).ok) return null
        if (!media.run(PreviewCommand.mixed(video, mic, startMs, micStart, seconds, x)).ok) return null
        return PreviewClips(o, m, x)
    }

    fun clear() {
        File(cacheDir, "preview").listFiles()?.forEach { it.delete() }
    }
}
