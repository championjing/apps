package com.mixva.app.data.db

import androidx.room.*
import com.mixva.app.data.db.entity.PendingDeletionEntity

@Dao
interface PendingDeletionDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(p: PendingDeletionEntity): Long
    @Query("SELECT * FROM pending_deletions WHERE target=:target") suspend fun byTarget(target: String): List<PendingDeletionEntity>
    @Query("DELETE FROM pending_deletions WHERE id=:id") suspend fun delete(id: Long)
    @Query("UPDATE pending_deletions SET attempts=attempts+1, last_error=:err WHERE id=:id") suspend fun bump(id: Long, err: String?)

    @Query("SELECT * FROM pending_deletions WHERE target='private' AND record_id IN (:ids)") suspend fun privateFor(ids: List<Long>): List<PendingDeletionEntity>
    @Query("SELECT * FROM pending_deletions WHERE target='private' AND record_id IS NULL") suspend fun orphanPrivate(): List<PendingDeletionEntity>
    @Query("SELECT * FROM pending_deletions WHERE target=:t AND uri=:uri LIMIT 1") suspend fun byTargetUri(t: String, uri: String): PendingDeletionEntity?
    @Query("DELETE FROM pending_deletions WHERE record_id IN (:ids)") suspend fun deleteForRecords(ids: List<Long>)
}
