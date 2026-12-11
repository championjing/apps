package com.mixva.app.data.repo

import androidx.room.withTransaction
import com.mixva.app.data.db.MixVaDatabase
import com.mixva.app.data.db.entity.CleanupRunEntity
import com.mixva.app.data.db.entity.PendingDeletionEntity
import com.mixva.app.data.db.entity.RecordEntity
import com.mixva.app.domain.cleanup.CleanupStore
import com.mixva.app.domain.cleanup.PendingInsert

class CleanupStoreImpl(private val db: MixVaDatabase) : CleanupStore {
    private val records = db.recordDao()
    private val tags = db.tagDao()
    private val pending = db.pendingDeletionDao()
    private val runs = db.cleanupRunDao()

    override suspend fun savedOlderThan(cutoff: Long) = records.savedOlderThan(cutoff)
    override suspend fun exportedUnsavedOlderThan(cutoff: Long) = records.exportedUnsavedOlderThan(cutoff)
    override suspend fun draftsOlderThan(cutoff: Long) = records.draftsOlderThan(cutoff)
    override suspend fun pendingPrivateFor(recordIds: Set<Long>) =
        if (recordIds.isEmpty()) emptyList() else pending.privateFor(recordIds.toList())
    override suspend fun orphanPrivatePending() = pending.orphanPrivate()

    override suspend fun applyDeletions(deleteIds: Set<Long>, purgeIds: Set<Long>, inserts: List<PendingInsert>, now: Long) {
        db.withTransaction {
            if (deleteIds.isNotEmpty()) records.deleteByIds(deleteIds.toList())
            tags.deleteOrphans()
            purgeIds.forEach { records.purgeForCleanup(it, now) }
            inserts.forEach { p ->
                if (pending.byTargetUri(p.target, p.uri) == null) {
                    pending.insert(PendingDeletionEntity(recordId = p.recordId, target = p.target, uri = p.uri, createdAt = now))
                }
            }
        }
    }

    override suspend fun pendingByTarget(target: String) = pending.byTarget(target)
    override suspend fun deletePending(id: Long) = pending.delete(id)
    override suspend fun logCleanup(run: CleanupRunEntity) { runs.insert(run) }
    override suspend fun trimCleanupRuns(keep: Int) = runs.trim(keep)
    override suspend fun recordIdBySourceUri(uri: String) = records.bySourceUri(uri)?.id
    override suspend fun clearSourceUri(recordId: Long, now: Long) = records.clearSourceUri(recordId, now)
}
