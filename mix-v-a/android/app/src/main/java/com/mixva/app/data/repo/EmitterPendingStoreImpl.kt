package com.mixva.app.data.repo

import com.mixva.app.data.db.MixVaDatabase
import com.mixva.app.domain.emitter.EmitterPendingStore

class EmitterPendingStoreImpl(private val db: MixVaDatabase) : EmitterPendingStore {
    private val dao = db.pendingDeletionDao()
    override suspend fun pendingEmitter() = dao.byTarget("emitter")
    override suspend fun deletePending(id: Long) = dao.delete(id)
    override suspend fun bumpAttempt(id: Long, error: String?) = dao.bump(id, error)
}
