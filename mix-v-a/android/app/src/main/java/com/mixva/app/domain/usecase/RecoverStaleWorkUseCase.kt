package com.mixva.app.domain.usecase

import com.mixva.app.data.repo.FileStore
import com.mixva.app.data.repo.RecordRepository

class RecoverStaleWorkUseCase(
    private val repo: RecordRepository,
    private val fileStore: FileStore
) {
    suspend fun recover(activeSaveNames: Set<String>, activeExportIds: Set<Long>, now: Long): Int {
        repo.savingRows().filter { it.fileName !in activeSaveNames }.forEach { repo.markSaveFailed(it.id, now) }
        repo.savedWithLocal().forEach { row ->
            val path = row.localUri ?: return@forEach
            val deleted = fileStore.delete(path)
            repo.consumeLocal(row.id, now)
            if (!deleted) repo.enqueueDeletion(row.id, "private", path, now)
        }
        var requeued = 0
        repo.inFlightExportRows().filter { it.id !in activeExportIds }.forEach { row ->
            if (row.exportAttempts < 3) { repo.setExportState(row.id, "queued"); requeued++ }
            else repo.setExportState(row.id, "failed")
        }
        return requeued
    }
}
