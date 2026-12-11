package com.mixva.app.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "cleanup_runs")
data class CleanupRunEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "cutoff_days") val cutoffDays: Int,
    @ColumnInfo(name = "deleted_records") val deletedRecords: Int = 0,
    @ColumnInfo(name = "freed_bytes") val freedBytes: Long = 0,
    @ColumnInfo(name = "emitter_deleted_count") val emitterDeletedCount: Int = 0,
    val result: String,
    @ColumnInfo(name = "started_at") val startedAt: Long,
    @ColumnInfo(name = "finished_at") val finishedAt: Long? = null
)
