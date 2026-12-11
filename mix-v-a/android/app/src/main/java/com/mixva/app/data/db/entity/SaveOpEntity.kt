package com.mixva.app.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "save_ops",
    foreignKeys = [ForeignKey(entity = RecordEntity::class, parentColumns = ["id"], childColumns = ["record_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("record_id"), Index(value = ["record_id", "attempt"], unique = true)]
)
data class SaveOpEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val record_id: Long, val attempt: Int, val result: String,
    @ColumnInfo(name = "started_at") val started_at: Long,
    @ColumnInfo(name = "finished_at") val finished_at: Long? = null
)
