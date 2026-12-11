package com.mixva.app.data.db

import androidx.room.*
import com.mixva.app.data.db.entity.RecordEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface RecordDao {
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insert(r: RecordEntity): Long
    @Update suspend fun update(r: RecordEntity)
    @Query("SELECT * FROM records WHERE id=:id") suspend fun byId(id: Long): RecordEntity?
    @Query("SELECT * FROM records ORDER BY created_at DESC") fun observeAll(): Flow<List<RecordEntity>>
    @Query("UPDATE records SET save_state='saving' WHERE id=:id AND save_state='pending'") suspend fun claimSave(id: Long): Int
    @Query("UPDATE records SET save_state=:state WHERE id=:id") suspend fun setSaveState(id: Long, state: String)
    @Query("UPDATE records SET export_state=:state WHERE id=:id") suspend fun setExportState(id: Long, state: String)
    @Query("UPDATE records SET local_uri=NULL, local_uri_purged_at=:ts WHERE id=:id") suspend fun purgeLocal(id: Long, ts: Long)
    @Query("SELECT * FROM records WHERE save_state='saving'") suspend fun savingRows(): List<RecordEntity>
    @Query("SELECT * FROM records WHERE export_state IN ('queued','exporting')") suspend fun inFlightExportRows(): List<RecordEntity>
    @Query("SELECT * FROM records WHERE save_state='saved' AND local_uri IS NOT NULL") suspend fun savedWithLocal(): List<RecordEntity>
    @Query("DELETE FROM records WHERE id=:id") suspend fun deleteById(id: Long)
}
