package com.mixva.app.domain.preview

import java.util.Locale

object PreviewCommand {
    private fun sec(ms: Long) = String.format(Locale.US, "%.3f", ms / 1000.0)
    private fun vol(v: Float) = String.format(Locale.US, "%.2f", v.coerceIn(0f, 3f))

    fun original(video: String, startMs: Long, seconds: Int, out: String, volume: Float = 1f): List<String> =
        listOf("-y", "-ss", sec(startMs), "-i", video, "-t", seconds.toString(),
            "-map", "0:a:0?", "-filter:a", "volume=${vol(volume)}",
            "-c:a", "aac", "-b:a", "192k", out)

    private fun delayFilter(delayMs: Int) = if (delayMs > 0) ",adelay=$delayMs:all=1" else ""

    fun mic(
        mic: String,
        startMs: Long,
        seconds: Int,
        out: String,
        volume: Float = 1f,
        delayMs: Int = 0
    ): List<String> =
        listOf("-y", "-ss", sec(startMs), "-i", mic, "-t", seconds.toString(),
            "-map", "0:a:0?", "-filter:a", "volume=${vol(volume)}${delayFilter(delayMs)}",
            "-c:a", "aac", "-b:a", "192k", out)

    fun mixed(
        video: String,
        mic: String,
        videoStartMs: Long,
        micStartMs: Long,
        seconds: Int,
        out: String,
        refVolume: Float = 1f,
        micVolume: Float = 1f,
        micDelayMs: Int = 0
    ): List<String> = listOf(
        "-y", "-ss", sec(videoStartMs), "-i", video, "-ss", sec(micStartMs), "-i", mic,
        "-t", seconds.toString(), "-filter_complex",
        "[0:a]volume=${vol(refVolume)}[a0];[1:a]volume=${vol(micVolume)}${delayFilter(micDelayMs)}[a1];" +
            "[a0][a1]amix=inputs=2:duration=longest:normalize=0",
        "-c:a", "aac", "-b:a", "192k", out
    )
}
