package com.mixva.app.domain.cleanup

import com.mixva.app.data.db.entity.CleanupRunEntity
import com.mixva.app.data.db.entity.PendingDeletionEntity
import com.mixva.app.data.db.entity.RecordEntity
import com.mixva.app.data.repo.FakeFileStore
import com.mixva.app.domain.emitter.EmitterFile
import com.mixva.app.domain.emitter.EmitterRepository
import com.mixva.app.domain.emitter.EmitterStats
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class CleanupUseCaseTest {
    private class FakeStore : CleanupStore {
        var saved = mutableListOf<RecordEntity>()
        var unsaved = mutableListOf<RecordEntity>()
        var drafts = mutableListOf<RecordEntity>()
        var privatePending = mutableListOf<PendingDeletionEntity>()
        val deletedRecords = mutableSetOf<Long>()
        val purged = mutableSetOf<Long>()
        val pending = mutableListOf<PendingDeletionEntity>()
        var audit: CleanupRunEntity? = null
        var sourceMap = mutableMapOf<String, Long>()
        var cleared = mutableSetOf<Long>()
        override suspend fun savedOlderThan(cutoff: Long) = saved
        override suspend fun exportedUnsavedOlderThan(cutoff: Long) = unsaved
        override suspend fun draftsOlderThan(cutoff: Long) = drafts
        override suspend fun pendingPrivateFor(recordIds: Set<Long>) = privatePending.filter { it.recordId in recordIds }
        override suspend fun orphanPrivatePending() = privatePending.filter { it.recordId == null }
        override suspend fun applyDeletions(deleteIds: Set<Long>, purgeIds: Set<Long>, inserts: List<PendingInsert>, now: Long) {
            deletedRecords += deleteIds
            purged += purgeIds
            inserts.forEach { ins ->
                if (pending.none { it.target == ins.target && it.uri == ins.uri }) {
                    pending += PendingDeletionEntity(recordId = ins.recordId, target = ins.target, uri = ins.uri, createdAt = now)
                }
            }
        }
        override suspend fun trimCleanupRuns(keep: Int) {}
        override suspend fun pendingByTarget(target: String) = (privatePending + pending).filter { it.target == target }
        override suspend fun deletePending(id: Long) {
            pending.removeAll { it.id == id }
            privatePending.removeAll { it.id == id }
        }
        override suspend fun logCleanup(run: CleanupRunEntity) { audit = run }
        override suspend fun recordIdBySourceUri(uri: String) = sourceMap[uri]
        override suspend fun clearSourceUri(recordId: Long, now: Long) { cleared += recordId }
    }

    private class FakeEmitter(var ok: Boolean = true) : EmitterRepository {
        val deleted = mutableListOf<String>()
        override suspend fun list(treeUri: String) = listOf(EmitterFile("a.wav", "e/a", 10))
        override suspend fun delete(uri: String): Boolean { deleted += uri; return ok }
        override suspend fun stats(treeUri: String) = EmitterStats(1, 10)
    }

    private fun rec(id: Long, local: String? = null) = RecordEntity(
        id = id, fileName = "f$id.mp4", videoUri = "v$id", durationMs = 1000,
        offsetMs = 0, localUri = local, createdAt = 1
    )

    private fun use(store: FakeStore, emitter: FakeEmitter, files: FakeFileStore) =
        CleanupUseCase(store, emitter, files)

    @Test fun `saved old records deleted and private files removed`() = runTest {
        val s = FakeStore().apply {
            saved += rec(1, "/p/1.mp4")
            privatePending += PendingDeletionEntity(id = 9, recordId = 1, target = "private", uri = "/p/stale", createdAt = 1)
        }
        val files = FakeFileStore()
        val r = use(s, FakeEmitter(), files).run(10, 100L, emptySet())
        assertEquals(setOf(1L), s.deletedRecords)
        assertTrue(files.deleted.contains("/p/stale"))
        assertEquals("ok", r.result)
        assertNotNull(s.audit)
    }

    @Test fun `exported unsaved is purged not deleted`() = runTest {
        val s = FakeStore().apply { unsaved += rec(2, "/p/2.mp4") }
        val files = FakeFileStore()
        use(s, FakeEmitter(), files).run(10, 100L, emptySet())
        assertEquals(setOf(2L), s.purged)
        assertTrue(s.deletedRecords.isEmpty())
        assertTrue(files.deleted.contains("/p/2.mp4"))
    }

    @Test fun `old draft is deleted`() = runTest {
        val s = FakeStore().apply { drafts += rec(3, "/p/3.mp4") }
        use(s, FakeEmitter(), FakeFileStore()).run(10, 100L, emptySet())
        assertEquals(setOf(3L), s.deletedRecords)
    }

    @Test fun `selected emitter wav deleted and marked`() = runTest {
        val s = FakeStore().apply { sourceMap["e/a"] = 7L }
        val e = FakeEmitter()
        val r = use(s, e, FakeFileStore()).run(10, 100L, setOf("e/a"))
        assertEquals(listOf("e/a"), e.deleted)
        assertEquals(setOf(7L), s.cleared)
        assertEquals(1, r.emitterDeletedCount)
    }

    @Test fun `file delete failure yields partial and keeps pending`() = runTest {
        val s = FakeStore().apply { unsaved += rec(4, "/p/4.mp4") }
        val files = FakeFileStore().apply { failDelete = true }
        val r = use(s, FakeEmitter(), files).run(10, 100L, emptySet())
        assertEquals("partial", r.result)
        assertTrue(s.pending.any { it.uri == "/p/4.mp4" })
    }

    @Test fun `emitter delete failure enqueues`() = runTest {
        val s = FakeStore()
        val r = use(s, FakeEmitter(ok = false), FakeFileStore()).run(10, 100L, setOf("e/a"))
        assertEquals("partial", r.result)
        assertTrue(s.pending.any { it.target == "emitter" && it.uri == "e/a" })
    }
}
