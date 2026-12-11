package com.mixva.app.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mixva.app.data.repo.RecordRepository
import kotlinx.coroutines.launch

class HomeViewModel(private val repo: RecordRepository) : ViewModel() {
    val records = repo.observeAll()


    fun startAlign(fileName: String, videoUri: String, micUri: String?, durationMs: Long, onCreated: (Long) -> Unit) =
        viewModelScope.launch {
            val id = repo.createDraft(fileName, videoUri, durationMs, 0, System.currentTimeMillis())
            repo.setSource(id, micUri?.substringAfterLast('/'), micUri)
            onCreated(id)
        }

    fun retry(id: Long, enqueue: (Long) -> Unit) = viewModelScope.launch {
        repo.resetExportAttempts(id)
        repo.setExportState(id, "queued")
        enqueue(id)
    }
}
