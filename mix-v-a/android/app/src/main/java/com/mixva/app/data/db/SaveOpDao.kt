package com.mixva.app.data.db

import androidx.room.*
import com.mixva.app.data.db.entity.SaveOpEntity

@Dao
interface SaveOpDao {
    @Query("SELECT COALESCE(MAX(attempt),0)+1 FROM save_ops WHERE record_id=:recordId") suspend fun nextAttempt(recordId: Long): Int
    @Insert suspend fun insert(op: SaveOpEntity): Long
    @Query("DELETE FROM save_ops WHERE record_id=:recordId") suspend fun deleteFor(recordId: Long)
}
