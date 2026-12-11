package com.mixva.app.data.db

import androidx.room.*
import com.mixva.app.data.db.entity.RecordTagEntity
import com.mixva.app.data.db.entity.TagEntity

@Dao
interface TagDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertTag(t: TagEntity): Long
    @Query("SELECT * FROM tags WHERE name=:name") suspend fun byName(name: String): TagEntity?
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun link(rt: RecordTagEntity)
    @Query("DELETE FROM record_tags WHERE record_id=:recordId AND tag_id=:tagId") suspend fun unlink(recordId: Long, tagId: Long)
    @Query("DELETE FROM tags WHERE id NOT IN (SELECT tag_id FROM record_tags)") suspend fun deleteOrphans()
}
