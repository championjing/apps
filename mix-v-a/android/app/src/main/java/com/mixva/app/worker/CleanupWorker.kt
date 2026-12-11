package com.mixva.app.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.mixva.app.MixVaApp

class CleanupWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as MixVaApp).container
        val days = inputData.getInt(KEY_DAYS, 10)
        val uris = inputData.getStringArray(KEY_URIS)?.toSet() ?: emptySet()
        return runCatching {
            c.cleanupUseCase.run(days, System.currentTimeMillis(), uris)
            Result.success()
        }.getOrElse { Result.failure() }
    }

    companion object {
        const val KEY_DAYS = "days"
        const val KEY_URIS = "uris"
        const val UNIQUE_NAME = "cleanup/run"
    }
}
