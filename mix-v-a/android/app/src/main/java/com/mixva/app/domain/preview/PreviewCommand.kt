package com.mixva.app.domain.preview

import java.util.Locale

object PreviewCommand {
    private fun sec(ms: Long) = String.format(Locale.US, "%.3f", ms / 1000.0)

    fun original(video: String, startMs: Long, seconds: Int, out: String): List<String> =
        listOf("-y", "-ss", sec(startMs), "-i", video, "-t", seconds.toString(),
            "-map", "0:a:0?", "-c:a", "aac", "-b:a", "192k", out)

    fun mic(mic: String, startMs: Long, seconds: Int, out: String): List<String> =
        listOf("-y", "-ss", sec(startMs), "-i", mic, "-t", seconds.toString(),
            "-map", "0:a:0?", "-c:a", "aac", "-b:a", "192k", out)

    fun mixed(video: String, mic: String, videoStartMs: Long, micStartMs: Long, seconds: Int, out: String): List<String> =
        listOf("-y", "-ss", sec(videoStartMs), "-i", video, "-ss", sec(micStartMs), "-i", mic,
            "-t", seconds.toString(), "-filter_complex", "[0:a][1:a]amix=inputs=2:duration=longest",
            "-c:a", "aac", "-b:a", "192k", out)
}
