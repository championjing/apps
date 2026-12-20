package com.mixva.app.domain.export

import kotlin.math.abs
import java.util.Locale

object ExportCommand {
    const val NAME_PREFIX = "MixVA_"
    private val OFFSET_SUFFIX = Regex("_mic_[pn]\\d+ms$")

    fun baseName(fileName: String): String =
        fileName.removeSuffix(".mp4")
            .removePrefix(NAME_PREFIX)
            .replace(OFFSET_SUFFIX, "")

    fun fileName(videoBase: String): String = "$NAME_PREFIX$videoBase.mp4"

    fun build(video: String, mic: String, offsetMs: Int, durationMs: Long, out: String): List<String> {
        val seconds = String.format(Locale.US, "%.3f", durationMs / 1000.0)
        val af = if (offsetMs > 0) "adelay=$offsetMs:all=1,apad" else "apad"
        val cmd = mutableListOf("-y", "-i", video)
        if (offsetMs < 0) {
            cmd += "-ss"
            cmd += String.format(Locale.US, "%.3f", abs(offsetMs) / 1000.0)
        }
        cmd += listOf("-i", mic, "-map", "0:v:0", "-map", "1:a:0",
            "-c:v", "copy", "-c:a", "aac", "-b:a", "320k", "-ar", "48000", "-ac", "2",
            "-af", af, "-t", seconds, out)
        return cmd
    }

    fun toCommandString(args: List<String>): String = args.joinToString(" ") { "'${it.replace("'", "'\\''")}'" }
}
