package com.mixva.app.data.repo

import com.mixva.app.data.db.TagDao
import com.mixva.app.data.db.entity.RecordTagEntity
import com.mixva.app.data.db.entity.TagEntity

class TagRepository(private val tags: TagDao) {
    suspend fun getOrCreate(name: String, now: Long): Long {
        tags.byName(name)?.let { return it.id }
        tags.insertTag(TagEntity(name = name, createdAt = now))
        return tags.byName(name)!!.id
    }
    suspend fun link(recordId: Long, tagId: Long) = tags.link(RecordTagEntity(recordId, tagId))
    suspend fun unlink(recordId: Long, tagId: Long) = tags.unlink(recordId, tagId)

    suspend fun toggle(recordId: Long, name: String, linked: Boolean, now: Long) {
        val tagId = getOrCreate(name, now)
        if (linked) tags.unlink(recordId, tagId) else tags.link(RecordTagEntity(recordId, tagId))
    }

    suspend fun add(recordId: Long, name: String, now: Long): String? {
        val t = name.trim()
        if (t.isEmpty()) return null
        tags.link(RecordTagEntity(recordId, getOrCreate(t, now)))
        return t
    }
    suspend fun deleteOrphans() = tags.deleteOrphans()
    fun observeAll(): kotlinx.coroutines.flow.Flow<List<String>> = tags.observeAll()
    fun observeLinks(): kotlinx.coroutines.flow.Flow<List<TagDao.RecordTagLink>> = tags.observeLinks()
}
