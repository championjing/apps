package com.mixva.app.domain.cleanup

import com.mixva.app.data.db.entity.CleanupRunEntity
import com.mixva.app.data.repo.FileStore
import com.mixva.app.domain.emitter.EmitterRepository

class CleanupUseCase(
    private val store: CleanupStore,
    private val emitter: EmitterRepository,
    private val files: FileStore
) {
    suspend fun run(cutoffDays: Int, now: Long, selectedEmitterUris: Set<String>): CleanupResult {
        val cutoff = now - cutoffDays * 86_400_000L
        val saved = store.savedOlderThan(cutoff)
        val unsaved = store.exportedUnsavedOlderThan(cutoff)
        val drafts = store.draftsOlderThan(cutoff)
        val savedIds = saved.map { it.id }.toSet()

        val captured = mutableSetOf<String>()
        store.pendingPrivateFor(savedIds).forEach { captured += it.uri }
        store.orphanPrivatePending().forEach { captured += it.uri }
        (saved + unsaved + drafts).forEach { it.localUri?.let { u -> captured += u } }

        val existingUris = (store.pendingPrivateFor(savedIds) + store.orphanPrivatePending()).map { it.uri }.toSet()
        val inserts = captured.filter { it !in existingUris }.map { PendingInsert(null, "private", it) }

        store.applyDeletions(savedIds + drafts.map { it.id }.toSet(), unsaved.map { it.id }.toSet(), inserts, now)

        var partial = false
        var freed = 0L
        store.pendingByTarget("private").forEach { p ->
            val size = java.io.File(p.uri).length()
            if (files.delete(p.uri)) {
                freed += size
                store.deletePending(p.id)
            } else partial = true
        }

        var emitterDeleted = 0
        selectedEmitterUris.forEach { uri ->
            if (emitter.delete(uri)) {
                emitterDeleted++
                store.recordIdBySourceUri(uri)?.let { store.clearSourceUri(it, now) }
            } else {
                store.applyDeletions(emptySet(), emptySet(), listOf(PendingInsert(null, "emitter", uri)), now)
                partial = true
            }
        }

        val result = if (partial) "partial" else "ok"
        store.logCleanup(
            CleanupRunEntity(
                cutoffDays = cutoffDays,
                deletedRecords = savedIds.size + drafts.size,
                freedBytes = freed,
                emitterDeletedCount = emitterDeleted,
                result = result,
                startedAt = now,
                finishedAt = now
            )
        )
        store.trimCleanupRuns(50)
        return CleanupResult(savedIds.size + drafts.size, freed, emitterDeleted, result)
    }
}
