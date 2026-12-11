package com.mixva.app.data.db

import androidx.room.*
import com.mixva.app.data.db.entity.PendingDeletionEntity

@Dao
interface PendingDeletionDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(p: PendingDeletionEntity): Long
    @Query("SELECT * FROM pending_deletions WHERE target=:target") suspend fun byTarget(target: String): List<PendingDeletionEntity>
    @Query("DELETE FROM pending_deletions WHERE id=:id") suspend fun delete(id: Long)
    @Query("UPDATE pending_deletions SET attempts=attempts+1, last_error=:err WHERE id=:id") suspend fun bump(id: Long, err: String?)
}
