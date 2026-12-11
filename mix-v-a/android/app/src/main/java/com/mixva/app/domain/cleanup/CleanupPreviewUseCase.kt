package com.mixva.app.domain.cleanup

import java.io.File

data class CleanupPlan(val candidateCount: Int, val reclaimBytes: Long, val unfinishedCount: Int)

class CleanupPreviewUseCase(private val store: CleanupStore) {
    suspend fun preview(cutoffDays: Int, now: Long): CleanupPlan {
        val cutoff = now - cutoffDays * 86_400_000L
        val saved = store.savedOlderThan(cutoff)
        val unsaved = store.exportedUnsavedOlderThan(cutoff)
        val drafts = store.draftsOlderThan(cutoff)
        val bytes = (saved + unsaved + drafts).sumOf { r -> r.localUri?.let { File(it).length() } ?: 0L }
        return CleanupPlan(saved.size + drafts.size, bytes, unsaved.size)
    }
}
