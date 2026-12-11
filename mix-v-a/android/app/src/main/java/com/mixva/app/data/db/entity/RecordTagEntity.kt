package com.mixva.app.data.db.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

@Entity(
    tableName = "record_tags", primaryKeys = ["record_id", "tag_id"],
    foreignKeys = [
        ForeignKey(entity = RecordEntity::class, parentColumns = ["id"], childColumns = ["record_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = TagEntity::class, parentColumns = ["id"], childColumns = ["tag_id"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index("record_id"), Index("tag_id")]
)
data class RecordTagEntity(val record_id: Long, val tag_id: Long)
