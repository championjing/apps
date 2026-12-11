package com.mixva.app.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mixva.app.data.db.entity.RecordEntity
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
    private val tags: TagRepository
) : ViewModel() {
    val records: StateFlow<List<HomeRecord>> =
        combine(repo.observeAll(), tags.observeLinks()) { rows, links ->
            val byRecord = links.groupBy({ it.recordId }, { it.name })
            rows.map { HomeRecord(it, byRecord[it.id].orEmpty()) }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allTags: StateFlow<List<String>> =
        tags.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun toggleTag(recordId: Long, name: String, linked: Boolean) = viewModelScope.launch {
        val tagId = tags.getOrCreate(name, System.currentTimeMillis())
        if (linked) tags.unlink(recordId, tagId) else tags.link(recordId, tagId)
    }

    fun addTag(recordId: Long, name: String, done: (String) -> Unit = {}) = viewModelScope.launch {
        val t = name.trim()
        if (t.isEmpty()) return@launch
        val tagId = tags.getOrCreate(t, System.currentTimeMillis())
        tags.link(recordId, tagId)
        done(t)
    }

    fun retry(id: Long, enqueue: (Long) -> Unit) = viewModelScope.launch {
        repo.resetExportAttempts(id)
        repo.setExportState(id, "queued")
        enqueue(id)
    }
}
