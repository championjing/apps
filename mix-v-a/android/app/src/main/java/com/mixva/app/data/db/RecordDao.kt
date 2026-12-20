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
    @Query("SELECT * FROM records") suspend fun all(): List<RecordEntity>
    @Query("SELECT * FROM records WHERE id IN (:ids)") suspend fun byIds(ids: List<Long>): List<RecordEntity>
    @Query("DELETE FROM records") suspend fun deleteAll()
    @Query("UPDATE records SET save_state='saving' WHERE id=:id AND save_state='pending'") suspend fun claimSave(id: Long): Int
    @Query("UPDATE records SET save_state=:state WHERE id=:id") suspend fun setSaveState(id: Long, state: String)
    @Query("UPDATE records SET export_state=:state WHERE id=:id") suspend fun setExportState(id: Long, state: String)
    @Query("UPDATE records SET local_uri=NULL, local_uri_purged_at=:ts WHERE id=:id") suspend fun purgeLocal(id: Long, ts: Long)
    @Query("SELECT * FROM records WHERE save_state='saving'") suspend fun savingRows(): List<RecordEntity>
    @Query("SELECT * FROM records WHERE export_state IN ('queued','exporting')") suspend fun inFlightExportRows(): List<RecordEntity>
    @Query("SELECT * FROM records WHERE save_state='saved' AND local_uri IS NOT NULL") suspend fun savedWithLocal(): List<RecordEntity>
    @Query("DELETE FROM records WHERE id=:id") suspend fun deleteById(id: Long)

    @Query("SELECT * FROM records WHERE created_at < :cutoff AND save_state='saved'") suspend fun savedOlderThan(cutoff: Long): List<RecordEntity>
    @Query("SELECT * FROM records WHERE created_at < :cutoff AND export_state='exported' AND save_state NOT IN ('saved','saving') AND local_uri IS NOT NULL") suspend fun exportedUnsavedOlderThan(cutoff: Long): List<RecordEntity>
    @Query("SELECT * FROM records WHERE created_at < :cutoff AND export_state='failed' AND save_state='pending' AND local_uri_purged_at IS NULL") suspend fun draftsOlderThan(cutoff: Long): List<RecordEntity>
    @Query("SELECT * FROM records WHERE source_uri=:uri LIMIT 1") suspend fun bySourceUri(uri: String): RecordEntity?
    @Query("UPDATE records SET local_uri=NULL, local_uri_purged_at=:ts, export_state='failed', save_state='pending' WHERE id=:id") suspend fun purgeForCleanup(id: Long, ts: Long)
    @Query("UPDATE records SET emitter_deleted_at=:ts, source_uri=NULL WHERE id=:id") suspend fun clearSourceUri(id: Long, ts: Long)
    @Query("DELETE FROM records WHERE id IN (:ids)") suspend fun deleteByIds(ids: List<Long>)
    @Query("UPDATE records SET export_progress=:p WHERE id=:id") suspend fun setExportProgress(id: Long, p: Int)
    @Query("UPDATE records SET local_uri=:path, export_state='exported', export_progress=100 WHERE id=:id") suspend fun markExported(id: Long, path: String)
    @Query("UPDATE records SET export_attempts=export_attempts+1 WHERE id=:id") suspend fun incExportAttempts(id: Long)
}
