package com.mixva.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.mixva.app.data.db.entity.GainRecordEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface GainRecordDao {
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insert(record: GainRecordEntity): Long
    @Query("SELECT * FROM gain_records ORDER BY created_at DESC") fun observeAll(): Flow<List<GainRecordEntity>>
    @Query("DELETE FROM gain_records WHERE id=:id") suspend fun deleteById(id: Long)
    @Query("DELETE FROM gain_records") suspend fun deleteAll()
}
