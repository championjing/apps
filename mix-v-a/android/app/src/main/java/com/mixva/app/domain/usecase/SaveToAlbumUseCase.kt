package com.mixva.app.domain.usecase

import android.database.sqlite.SQLiteConstraintException
import com.mixva.app.data.repo.AlbumRepository
import com.mixva.app.data.repo.RecordRepository
import com.mixva.app.data.repo.FileStore
import java.io.File

sealed interface SaveResult {
    data object Ok : SaveResult
    data object Duplicate : SaveResult
    data object NotPending : SaveResult
    data class Failed(val message: String) : SaveResult
}

class SaveToAlbumUseCase(
    private val repo: RecordRepository,
    private val album: AlbumRepository,
    private val fileStore: FileStore,
    private val relativePath: String
) {
    suspend fun save(recordId: Long, localPath: String, now: Long): SaveResult {
        if (repo.claimSave(recordId) != 1) return SaveResult.NotPending
        val record = repo.recordById(recordId) ?: return SaveResult.NotPending
        val name = File(localPath).name.ifBlank { record.fileName }
        return try {
            album.purgeStalePending(name, relativePath, now)
            val existing = album.findCompleted(name, relativePath)
            val entry = existing ?: album.insert(name, relativePath, localPath)
            val duplicate = existing != null
            try {
                repo.markSaved(recordId, entry.uri, now)
                repo.logSave(recordId, repo.nextSaveAttempt(recordId), if (duplicate) "duplicate" else "ok", now)
                finalizeLocal(recordId, localPath, now)
                if (duplicate) SaveResult.Duplicate else SaveResult.Ok
            } catch (e: SQLiteConstraintException) {
                repo.markSaved(recordId, null, now)
                repo.logSave(recordId, repo.nextSaveAttempt(recordId), "duplicate", now)
                finalizeLocal(recordId, localPath, now)
                SaveResult.Duplicate
            }
        } catch (e: Exception) {
            repo.markSaveFailed(recordId, now)
            repo.logSave(recordId, repo.nextSaveAttempt(recordId), "failed", now)
            SaveResult.Failed(e.message ?: "save failed")
        }
    }

    private suspend fun finalizeLocal(recordId: Long, localPath: String, now: Long) {
        val deleted = fileStore.delete(localPath)
        repo.consumeLocal(recordId, now)
        if (!deleted) repo.enqueueDeletion(recordId, "private", localPath, now)
    }
}
