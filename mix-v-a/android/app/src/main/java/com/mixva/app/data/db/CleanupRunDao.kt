package com.mixva.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.mixva.app.data.db.entity.CleanupRunEntity

@Dao
interface CleanupRunDao {
    @Insert suspend fun insert(r: CleanupRunEntity): Long
    @Query("SELECT COUNT(*) FROM cleanup_runs") suspend fun count(): Int
    @Query("DELETE FROM cleanup_runs WHERE id NOT IN (SELECT id FROM cleanup_runs ORDER BY id DESC LIMIT :keep)") suspend fun trim(keep: Int)
}
