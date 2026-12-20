package com.mixva.app.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "gain_records", indices = [Index(value = ["created_at"])])
data class GainRecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "file_name") val fileName: String,
    @ColumnInfo(name = "album_uri") val albumUri: String,
    @ColumnInfo(name = "source_name") val sourceName: String,
    @ColumnInfo(name = "duration_ms") val durationMs: Long,
    @ColumnInfo(name = "gain_db") val gainDb: Double,
    @ColumnInfo(name = "preset") val preset: String,
    @ColumnInfo(name = "lufs") val lufs: Double?,
    @ColumnInfo(name = "true_peak") val truePeakDbfs: Double?,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long,
    @ColumnInfo(name = "created_at") val createdAt: Long
)
