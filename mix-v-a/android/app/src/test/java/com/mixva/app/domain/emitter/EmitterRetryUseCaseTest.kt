package com.mixva.app.domain.emitter

import com.mixva.app.data.db.entity.PendingDeletionEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class EmitterRetryUseCaseTest {
    private class FakeStore : EmitterPendingStore {
        val rows = mutableListOf(
            PendingDeletionEntity(id = 1, recordId = null, target = "emitter", uri = "e/ok", createdAt = 1),
            PendingDeletionEntity(id = 2, recordId = null, target = "emitter", uri = "e/bad", createdAt = 1)
        )
        val bumped = mutableSetOf<Long>()
        override suspend fun pendingEmitter() = rows
        override suspend fun deletePending(id: Long) { rows.removeAll { it.id == id } }
        override suspend fun bumpAttempt(id: Long, error: String?) { bumped += id }
    }

    private class FakeEmitter : EmitterRepository {
        override suspend fun list(treeUri: String) = emptyList<EmitterFile>()
        override suspend fun delete(uri: String) = uri == "e/ok"
        override suspend fun stats(treeUri: String) = EmitterStats(0, 0)
    }

    @Test fun `deletes reachable and bumps failures`() = runTest {
        val store = FakeStore()
        val n = EmitterRetryUseCase(store, FakeEmitter()).consume()
        assertEquals(1, n)
        assertEquals(listOf(2L), store.rows.map { it.id })
        assertEquals(setOf(2L), store.bumped)
    }
}
