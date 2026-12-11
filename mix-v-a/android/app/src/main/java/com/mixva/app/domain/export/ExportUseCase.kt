package com.mixva.app.domain.export

import com.mixva.app.domain.media.MediaPort
import kotlin.math.abs

data class ExportInput(
    val recordId: Long, val videoPath: String, val micPath: String,
    val offsetMs: Int, val durationMs: Long, val videoBaseName: String,
    val outputName: String? = null
)

class ExportUseCase(private val media: MediaPort, private val outputDir: String) {
    suspend fun export(input: ExportInput, onProgress: suspend (Int) -> Unit): ExportOutcome {
        val name = input.outputName ?: ExportCommand.fileName(input.videoBaseName, input.offsetMs)
        val out = "$outputDir/$name"
        val args = ExportCommand.build(input.videoPath, input.micPath, input.offsetMs, input.durationMs, out)
        val r = media.run(args, input.durationMs, onProgress)
        if (!r.ok) return ExportOutcome.Failed(r.error ?: "export failed", r.retryable)
        val probe = media.probe(out)
        if (probe == null || probe.durationMs <= 0 || abs(probe.durationMs - input.durationMs) > 1500) {
            return ExportOutcome.Failed("output validation failed", retryable = true)
        }
        return ExportOutcome.Exported(out)
    }
}
