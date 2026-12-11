package com.mixva.app.domain.cleanup

import com.mixva.app.data.db.entity.CleanupRunEntity
import com.mixva.app.data.db.entity.PendingDeletionEntity
import com.mixva.app.data.db.entity.RecordEntity

data class PendingInsert(val recordId: Long?, val target: String, val uri: String)

interface CleanupStore {
    suspend fun savedOlderThan(cutoff: Long): List<RecordEntity>
    /** export_state='exported' AND save_state NOT IN ('saved','saving') AND local_uri IS NOT NULL。 */
    suspend fun exportedUnsavedOlderThan(cutoff: Long): List<RecordEntity>
    suspend fun draftsOlderThan(cutoff: Long): List<RecordEntity>
    suspend fun pendingPrivateFor(recordIds: Set<Long>): List<PendingDeletionEntity>
    suspend fun orphanPrivatePending(): List<PendingDeletionEntity>

    /**
     * 单事务：删除 [deleteIds]（级联 record_tags/save_ops）、清孤立 tags；
     * 对 [purgeIds] 置 local_uri=NULL、local_uri_purged_at=now、export_state='failed'、save_state='pending'；
     * 按 (target,uri) 去重插入 [inserts]（已存在的 URI 保留原行）。
     */
    suspend fun applyDeletions(deleteIds: Set<Long>, purgeIds: Set<Long>, inserts: List<PendingInsert>, now: Long)

    suspend fun pendingByTarget(target: String): List<PendingDeletionEntity>
    suspend fun deletePending(id: Long)
    suspend fun logCleanup(run: CleanupRunEntity)
    suspend fun trimCleanupRuns(keep: Int)
    suspend fun recordIdBySourceUri(uri: String): Long?
    suspend fun clearSourceUri(recordId: Long, now: Long)
}
