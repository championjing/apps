package com.mixva.app.worker

import android.content.Context
import androidx.work.*
import com.mixva.app.MixVaApp
import com.mixva.app.domain.export.ExportInput
import com.mixva.app.domain.export.ExportOutcome

class ExportWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val id = inputData.getLong(KEY_RECORD_ID, -1L)
        val c = (applicationContext as MixVaApp).container
        val record = c.recordRepository.recordById(id) ?: return Result.failure()
        c.recordRepository.setExportState(id, "exporting")
        c.recordRepository.incExportAttempts(id)
        val attempt = record.exportAttempts + 1
        val video = c.pathResolver.videoPath(record.videoUri) ?: return fail(id)
        val mic = c.pathResolver.cacheMicPath(record.sourceUri) ?: return fail(id)
        val input = ExportInput(
            recordId = id, videoPath = video, micPath = mic,
            offsetMs = record.offsetMs.toInt(), durationMs = record.durationMs,
            videoBaseName = com.mixva.app.domain.export.ExportCommand.baseName(record.fileName),
            outputName = inputData.getString(KEY_NAME)
        )
        val outcome = c.exportUseCase.export(input) { p ->
            c.recordRepository.setExportProgress(id, p)
            setProgress(workDataOf(KEY_PROGRESS to p))
        }
        return when (outcome) {
            is ExportOutcome.Exported -> {
                c.recordRepository.markExported(id, outcome.path)
                WorkManager.getInstance(applicationContext).enqueueUniqueWork(
                    SaveWorker.uniqueName(record.fileName),
                    ExistingWorkPolicy.KEEP,
                    SaveWorker.request(id)
                )
                Result.success()
            }
            is ExportOutcome.Failed -> if (outcome.retryable && attempt < 3) {
                c.recordRepository.setExportState(id, "queued"); Result.retry()
            } else {
                c.recordRepository.setExportState(id, "failed"); Result.failure()
            }
        }
    }

    private suspend fun fail(id: Long): Result {
        (applicationContext as MixVaApp).container.recordRepository.setExportState(id, "failed")
        return Result.failure()
    }

    companion object {
        const val KEY_RECORD_ID = "record_id"
        const val KEY_PROGRESS = "progress"
        const val KEY_NAME = "output_name"
        fun uniqueName(recordId: Long) = "records/$recordId/export"
        fun request(id: Long, outputName: String? = null): OneTimeWorkRequest {
            val data = if (outputName != null) workDataOf(KEY_RECORD_ID to id, KEY_NAME to outputName)
            else workDataOf(KEY_RECORD_ID to id)
            return OneTimeWorkRequestBuilder<ExportWorker>()
                .setInputData(data)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, java.util.concurrent.TimeUnit.SECONDS)
                .build()
        }
    }
}
