package com.mixva.app.worker

import android.content.Context
import androidx.work.*
import com.mixva.app.MixVaApp
import com.mixva.app.domain.usecase.SaveResult

class SaveWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getLong(ExportWorker.KEY_RECORD_ID, -1L)
        val c = (applicationContext as MixVaApp).container
        val record = c.recordRepository.recordById(id) ?: return Result.failure()
        val local = record.localUri ?: return Result.failure()
        return when (c.saveToAlbumUseCase.save(id, local, System.currentTimeMillis())) {
            is SaveResult.Failed -> Result.retry()
            else -> Result.success()
        }
    }

    companion object {
        fun uniqueName(fileName: String) = "save/$fileName"
        fun request(id: Long) = OneTimeWorkRequestBuilder<SaveWorker>()
            .setInputData(workDataOf(ExportWorker.KEY_RECORD_ID to id))
            .build()
    }
}
