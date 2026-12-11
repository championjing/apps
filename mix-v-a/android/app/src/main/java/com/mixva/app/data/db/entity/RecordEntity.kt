package com.mixva.app.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

// 唯一索引对 NULL 视为互异，等价于 spec 的部分唯一索引
@Entity(tableName = "records", indices = [
    Index(value = ["album_uri"], unique = true),
    Index(value = ["created_at"]),
    Index(value = ["save_state"])
])
data class RecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "file_name") val fileName: String,
    @ColumnInfo(name = "video_uri") val videoUri: String,
    @ColumnInfo(name = "duration_ms") val durationMs: Long,
    @ColumnInfo(name = "offset_ms") val offsetMs: Long,
    @ColumnInfo(name = "source_wav") val sourceWav: String? = null,
    @ColumnInfo(name = "source_uri") val sourceUri: String? = null,
    @ColumnInfo(name = "video_stamp") val videoStamp: String? = null,
    @ColumnInfo(name = "local_uri") val localUri: String? = null,
    @ColumnInfo(name = "local_uri_purged_at") val localUriPurgedAt: Long? = null,
    @ColumnInfo(name = "album_uri") val albumUri: String? = null,
    @ColumnInfo(name = "export_state") val exportState: String = "queued",
    @ColumnInfo(name = "export_progress") val exportProgress: Int = 0,
    @ColumnInfo(name = "export_attempts") val exportAttempts: Int = 0,
    @ColumnInfo(name = "save_state") val saveState: String = "pending",
    @ColumnInfo(name = "emitter_deleted_at") val emitterDeletedAt: Long? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long
)
