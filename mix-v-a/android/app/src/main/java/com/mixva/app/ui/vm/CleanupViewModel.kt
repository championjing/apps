package com.mixva.app.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mixva.app.AppContainer
import com.mixva.app.domain.cleanup.CleanupPreviewUseCase
import com.mixva.app.domain.emitter.EmitterFile
import com.mixva.app.storage.EmitterPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

data class CleanupState(
    val days: Int = 10, val candidateCount: Int = 0, val reclaimBytes: Long = 0,
    val unfinished: Int = 0, val connected: Boolean = false, val stats: String = "",
    val wavs: List<EmitterFile> = emptyList(), val selected: Set<String> = emptySet(),
    val confirm: Boolean = false, val running: Boolean = false, val message: String? = null
)

class CleanupViewModel(private val c: AppContainer, private val prefs: EmitterPrefs) : ViewModel() {
    private val preview = CleanupPreviewUseCase(c.cleanupStore)
    private val _state = MutableStateFlow(CleanupState())
    val state: StateFlow<CleanupState> = _state

    fun refresh() = viewModelScope.launch {
        val now = System.currentTimeMillis()
        val plan = preview.preview(_state.value.days, now)
        val tree = prefs.treeUri()
        val files = tree?.let { c.emitterRepository.list(it) }
        val stats = tree?.let { c.emitterRepository.stats(it) }
        _state.value = _state.value.copy(
            candidateCount = plan.candidateCount, reclaimBytes = plan.reclaimBytes,
            unfinished = plan.unfinishedCount, connected = files != null,
            stats = stats?.let { "已用 ${it.usedBytes / 1024 / 1024} MB · ${it.fileCount} 个文件" } ?: "",
            wavs = files ?: emptyList()
        )
        tree?.let { c.emitterRetry.consume() }
    }

    fun setDays(d: Int) { _state.value = _state.value.copy(days = d); refresh() }

    fun toggle(uri: String) {
        val s = _state.value.selected.toMutableSet()
        if (!s.add(uri)) s.remove(uri)
        _state.value = _state.value.copy(selected = s)
    }

    fun askConfirm() { _state.value = _state.value.copy(confirm = true) }
    fun dismiss() { _state.value = _state.value.copy(confirm = false) }

    fun confirm(onDone: () -> Unit) = viewModelScope.launch {
        _state.value = _state.value.copy(confirm = false, running = true)
        val r = c.cleanupUseCase.run(_state.value.days, System.currentTimeMillis(), _state.value.selected)
        _state.value = _state.value.copy(running = false, message = "清理完成：删除 ${r.deletedRecords} 条，回收 ${r.freedBytes / 1024 / 1024} MB")
        refresh()
        onDone()
    }
}
