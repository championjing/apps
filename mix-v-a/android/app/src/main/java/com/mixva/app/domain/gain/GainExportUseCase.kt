package com.mixva.app.domain.gain

import com.mixva.app.domain.export.ExportCommand
import com.mixva.app.domain.export.ExportInput
import com.mixva.app.domain.export.ExportOutcome
import com.mixva.app.domain.media.MediaPort
import com.mixva.app.data.repo.AlbumRepository
import java.io.File
import java.util.Locale
import kotlin.math.abs

object GainExportCommand {
    const val PREVIEW_SECONDS = 10

    private fun gain(db: Double): String = String.format(Locale.US, "%.1f", db)
    private const val LIMITER = "alimiter=limit=0.841:attack=5:release=50"

    fun audioFilter(gainDb: Double): String = "volume=${gain(gainDb)}dB,$LIMITER"

    fun build(input: String, gainDb: Double, durationMs: Long, out: String): List<String> {
        val seconds = String.format(Locale.US, "%.3f", durationMs / 1000.0)
        return listOf(
            "-y", "-i", input,
            "-map", "0:v:0", "-map", "0:a:0",
            "-c:v", "copy", "-c:a", "aac", "-b:a", "320k", "-ar", "48000", "-ac", "2",
            "-af", audioFilter(gainDb), "-t", seconds, out
        )
    }

    fun preview(input: String, gainDb: Double, startMs: Long, out: String): List<String> {
        val start = String.format(Locale.US, "%.3f", startMs / 1000.0)
        return listOf(
            "-y", "-ss", start, "-i", input, "-t", PREVIEW_SECONDS.toString(),
            "-map", "0:v:0", "-map", "0:a:0",
            "-c:v", "copy", "-c:a", "aac", "-b:a", "192k",
            "-af", audioFilter(gainDb), out
        )
    }

    fun previewReencode(input: String, gainDb: Double, startMs: Long, out: String): List<String> {
        val start = String.format(Locale.US, "%.3f", startMs / 1000.0)
        return listOf(
            "-y", "-ss", start, "-i", input, "-t", PREVIEW_SECONDS.toString(),
            "-map", "0:v:0", "-map", "0:a:0",
            "-c:v", "libx264", "-preset", "veryfast", "-crf", "28", "-pix_fmt", "yuv420p",
            "-vf", "scale=-2:720", "-c:a", "aac", "-b:a", "192k",
            "-af", audioFilter(gainDb), "-movflags", "+faststart", out
        )
    }

    fun previewStartMs(durationMs: Long): Long {
        val center = durationMs / 2
        return (center - PREVIEW_SECONDS * 500L).coerceIn(0, (durationMs - PREVIEW_SECONDS * 1000L).coerceAtLeast(0))
    }
}

data class GainExportInput(
    val inputPath: String,
    val durationMs: Long,
    val videoBaseName: String,
    val gainDb: Double
)

sealed interface GainExportOutcome {
    data class Saved(val albumUri: String, val displayName: String, val sizeBytes: Long) : GainExportOutcome
    data class SaveFailed(val localPath: String, val displayName: String, val message: String) : GainExportOutcome
    data class Failed(val message: String) : GainExportOutcome
}

class GainExportUseCase(
    private val media: MediaPort,
    private val album: AlbumRepository,
    private val outputDir: String,
    private val relativePath: String = "Movies/MixVA"
) {
    suspend fun export(input: GainExportInput, onProgress: suspend (Int) -> Unit): GainExportOutcome {
        val dir = File(outputDir).apply { mkdirs() }
        val name = uniqueName(input)
        val local = File(dir, name).absolutePath
        val args = GainExportCommand.build(input.inputPath, input.gainDb, input.durationMs, local)
        val run = media.run(args, input.durationMs, onProgress)
        if (!run.ok) return GainExportOutcome.Failed(run.error ?: "导出失败")
        val probe = media.probe(local)
        if (probe == null || probe.durationMs <= 0 || abs(probe.durationMs - input.durationMs) > 1500) {
            File(local).delete()
            return GainExportOutcome.Failed("导出结果校验失败")
        }
        val size = File(local).length()
        return try {
            val entry = album.insert(name, relativePath, local)
            File(local).delete()
            GainExportOutcome.Saved(entry.uri, name, size)
        } catch (t: Throwable) {
            GainExportOutcome.SaveFailed(local, name, t.message ?: "保存到相册失败")
        }
    }

    private suspend fun uniqueName(input: GainExportInput): String {
        val base = ExportCommand.baseName(input.videoBaseName)
        val first = "MixVA_A_${base}.mp4"
        val exists = runCatching { album.findCompleted(first, relativePath) }
            .onFailure { android.util.Log.w("GainExport", "findCompleted failed", it) }
            .getOrNull()
        if (exists == null) return first
        val stamp = System.currentTimeMillis()
        return "MixVA_A_${base}_$stamp.mp4"
    }
}
