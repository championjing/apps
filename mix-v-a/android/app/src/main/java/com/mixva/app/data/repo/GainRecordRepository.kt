package com.mixva.app.data.repo

import com.mixva.app.data.db.GainRecordDao
import com.mixva.app.data.db.entity.GainRecordEntity

class GainRecordRepository(private val dao: GainRecordDao) {
    fun observeAll() = dao.observeAll()

    suspend fun add(record: GainRecordEntity): Long = dao.insert(record)

    suspend fun delete(id: Long) = dao.deleteById(id)

    suspend fun clear() = dao.deleteAll()
}
