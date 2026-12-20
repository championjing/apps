package com.mixva.app.data.repo

import com.mixva.app.data.db.*
import com.mixva.app.data.db.entity.*
import com.mixva.app.domain.state.SaveState

class RecordRepository(
    private val records: RecordDao,
    private val saveOps: SaveOpDao,
    private val deletions: PendingDeletionDao
) {
    suspend fun createDraft(fileName: String, videoUri: String, durationMs: Long, offsetMs: Long, createdAt: Long): Long =
        records.insert(RecordEntity(fileName = fileName, videoUri = videoUri, durationMs = durationMs,
            offsetMs = offsetMs, createdAt = createdAt, exportState = "queued", saveState = "pending"))

    suspend fun claimSave(id: Long): Int = records.claimSave(id)

    suspend fun setSaveStateForTest(id: Long, state: String) {
        val parsed = SaveState.entries.firstOrNull { it.db == state } ?: throw IllegalArgumentException("unknown save state $state")
        records.setSaveState(id, parsed.db)
    }

    suspend fun recordById(id: Long) = records.byId(id)
    suspend fun nextSaveAttempt(id: Long) = saveOps.nextAttempt(id)
    suspend fun logSave(id: Long, attempt: Int, result: String, now: Long) =
        saveOps.insert(SaveOpEntity(record_id = id, attempt = attempt, result = result, started_at = now, finished_at = now))
    suspend fun markSaved(id: Long, uri: String?, now: Long) = records.update(records.byId(id)!!.copy(saveState = "saved", albumUri = uri))
    suspend fun markSaveFailed(id: Long, now: Long) = records.setSaveState(id, "failed")
    suspend fun consumeLocal(id: Long, now: Long) = records.purgeLocal(id, now)
    suspend fun setExportState(id: Long, state: String) = records.setExportState(id, state)
    suspend fun savingRows() = records.savingRows()
    suspend fun inFlightExportRows() = records.inFlightExportRows()
    suspend fun savedWithLocal() = records.savedWithLocal()
    suspend fun incrementExportAttempts(id: Long) { val r = records.byId(id)!!; records.update(r.copy(exportAttempts = r.exportAttempts + 1)) }
    suspend fun pendingPrivate(): List<PendingDeletionEntity> = deletions.byTarget("private")
    suspend fun enqueueDeletion(recordId: Long?, target: String, uri: String, now: Long) =
        deletions.insert(PendingDeletionEntity(recordId = recordId, target = target, uri = uri, createdAt = now))
    suspend fun clearDeletion(id: Long) = deletions.delete(id)

    fun observeAll(): kotlinx.coroutines.flow.Flow<List<RecordEntity>> = records.observeAll()

    /** 清空首页全部合成记录，返回需要删除的私有副本路径，由调用方删除文件。 */
    suspend fun clearAllRecords(): List<String> {
        val rows = records.all()
        if (rows.isEmpty()) return emptyList()
        deletions.deleteForRecords(rows.map { it.id })
        records.deleteAll()
        return rows.mapNotNull { it.localUri }
    }

    /** 删除指定记录，返回需要删除的私有副本路径，由调用方删除文件。 */
    suspend fun deleteRecords(ids: Set<Long>): List<String> {
        if (ids.isEmpty()) return emptyList()
        val rows = records.byIds(ids.toList())
        if (rows.isEmpty()) return emptyList()
        deletions.deleteForRecords(rows.map { it.id })
        records.deleteByIds(rows.map { it.id })
        return rows.mapNotNull { it.localUri }
    }
    suspend fun setExportProgress(id: Long, p: Int) = records.setExportProgress(id, p)
    suspend fun markExported(id: Long, path: String) = records.markExported(id, path)
    suspend fun incExportAttempts(id: Long) = records.incExportAttempts(id)
    suspend fun resetExportAttempts(id: Long) {
        val r = records.byId(id) ?: return
        records.update(r.copy(exportAttempts = 0))
    }

    suspend fun setSource(recordId: Long, wavName: String?, wavUri: String?) {
        val r = records.byId(recordId) ?: return
        records.update(r.copy(sourceWav = wavName, sourceUri = wavUri))
    }

    suspend fun setVideoStamp(id: Long, stamp: String?) {
        val r = records.byId(id) ?: return
        records.update(r.copy(videoStamp = stamp))
    }

    suspend fun setFileName(id: Long, name: String) {
        val r = records.byId(id) ?: return
        records.update(r.copy(fileName = name))
    }

    suspend fun updateOffset(id: Long, offsetMs: Long) {
        val r = records.byId(id) ?: return
        records.update(r.copy(offsetMs = offsetMs))
    }
}
