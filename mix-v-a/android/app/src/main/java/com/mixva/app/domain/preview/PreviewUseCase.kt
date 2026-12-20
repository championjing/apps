package com.mixva.app.domain.preview

import com.mixva.app.domain.media.MediaPort
import java.io.File

class PreviewUseCase(private val media: MediaPort, private val cacheDir: File) {
    suspend fun build(
        video: String,
        mic: String,
        offsetMs: Int,
        startMs: Long,
        seconds: Int = 12,
        refVolume: Float = 1f,
        micVolume: Float = 1f
    ): PreviewClips? {
        val dir = File(cacheDir, "preview").apply { mkdirs() }
        val o = File(dir, "original.m4a").absolutePath
        val m = File(dir, "mic.m4a").absolutePath
        val x = File(dir, "mixed.m4a").absolutePath
        val idealMicStart = startMs - offsetMs
        val micStart = idealMicStart.coerceAtLeast(0)
        val micDelay = (-idealMicStart).coerceAtLeast(0).toInt()
        if (!media.run(PreviewCommand.original(video, startMs, seconds, o, refVolume)).ok) return null
        if (!media.run(PreviewCommand.mic(mic, micStart, seconds, m, micVolume, micDelay)).ok) return null
        if (!media.run(PreviewCommand.mixed(video, mic, startMs, micStart, seconds, x, refVolume, micVolume, micDelay)).ok) return null
        return PreviewClips(o, m, x)
    }

    fun clear() {
        File(cacheDir, "preview").listFiles()?.forEach { it.delete() }
    }
}
