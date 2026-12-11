package com.mixva.app.domain.emitter

import com.mixva.app.data.db.entity.PendingDeletionEntity

interface EmitterPendingStore {
    suspend fun pendingEmitter(): List<PendingDeletionEntity>
    suspend fun deletePending(id: Long)
    suspend fun bumpAttempt(id: Long, error: String?)
}

class EmitterRetryUseCase(
    private val store: EmitterPendingStore,
    private val emitter: EmitterRepository
) {
    /** 连接发射器时调用；返回成功补删条数。 */
    suspend fun consume(): Int {
        var ok = 0
        store.pendingEmitter().toList().forEach { p ->
            if (emitter.delete(p.uri)) { store.deletePending(p.id); ok++ }
            else store.bumpAttempt(p.id, "delete failed")
        }
        return ok
    }
}
