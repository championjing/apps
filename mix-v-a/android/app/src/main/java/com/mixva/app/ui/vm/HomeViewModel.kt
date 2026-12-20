package com.mixva.app.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mixva.app.data.db.entity.RecordEntity
import com.mixva.app.data.db.entity.GainRecordEntity
import com.mixva.app.data.repo.FileStore
import com.mixva.app.data.repo.GainRecordRepository
import com.mixva.app.data.repo.RecordRepository
import com.mixva.app.data.repo.TagRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class HomeRecord(val entity: RecordEntity, val tags: List<String>)

class HomeViewModel(
    private val repo: RecordRepository,
    private val tags: TagRepository,
    private val files: FileStore,
    private val gainRecordsRepo: GainRecordRepository
) : ViewModel() {
    val records: StateFlow<List<HomeRecord>> =
        combine(repo.observeAll(), tags.observeLinks()) { rows, links ->
            val byRecord = links.groupBy({ it.recordId }, { it.name })
            rows.map { HomeRecord(it, byRecord[it.id].orEmpty()) }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allTags: StateFlow<List<String>> =
        tags.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val gainRecords: StateFlow<List<GainRecordEntity>> =
        gainRecordsRepo.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun toggleTag(recordId: Long, name: String, linked: Boolean) = viewModelScope.launch {
        tags.toggle(recordId, name, linked, System.currentTimeMillis())
    }

    fun addTag(recordId: Long, name: String, done: (String) -> Unit = {}) = viewModelScope.launch {
        val t = name.trim()
        if (t.isEmpty()) return@launch
        tags.add(recordId, t, System.currentTimeMillis())
        done(t)
    }

    fun retry(id: Long, enqueue: (Long) -> Unit) = viewModelScope.launch {
        repo.resetExportAttempts(id)
        repo.setExportState(id, "queued")
        enqueue(id)
    }

    fun clearRecords() = viewModelScope.launch {
        repo.clearAllRecords().forEach { files.delete(it) }
        tags.deleteOrphans()
    }

    fun deleteRecords(ids: Set<Long>) = viewModelScope.launch {
        repo.deleteRecords(ids).forEach { files.delete(it) }
        tags.deleteOrphans()
    }

    fun deleteGainRecord(id: Long) = viewModelScope.launch {
        gainRecordsRepo.delete(id)
    }

    fun clearGainRecords() = viewModelScope.launch {
        gainRecordsRepo.clear()
    }
}
