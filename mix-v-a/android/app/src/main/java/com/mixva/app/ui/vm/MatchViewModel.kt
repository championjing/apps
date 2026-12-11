package com.mixva.app.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mixva.app.AppContainer
import com.mixva.app.domain.model.WavCandidate
import com.mixva.app.ui.design.fmtStamp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

data class MatchCandidate(val wav: WavCandidate, val gapMs: Long?, val score: Int)

data class MatchUiState(
    val baseMs: Long? = null,
    val candidates: List<MatchCandidate> = emptyList(),
    val selectedUri: String? = null,
    val message: String? = null
)

class MatchViewModel(private val c: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(MatchUiState())
    val state: StateFlow<MatchUiState> = _state

    fun scan() {
        val s = c.session
        val base = s.videoStampMs
        val list = s.wavs.map { w ->
            val gap = if (base != null && w.timestampMs != null) w.timestampMs - base else null
            val score = if (gap == null) 0 else (100 - abs(gap) / 1000.0 * 1.25).toInt().coerceIn(5, 100)
            MatchCandidate(w, gap, score)
        }.sortedWith(compareBy({ it.gapMs == null }, { abs(it.gapMs ?: Long.MAX_VALUE) }))
        _state.value = MatchUiState(base, list, list.firstOrNull()?.wav?.uri)
    }

    fun choose(uri: String) {
        _state.value = _state.value.copy(selectedUri = uri)
    }

    fun proceed(onCreated: (Long) -> Unit) = viewModelScope.launch {
        try {
            proceedInner(onCreated)
        } catch (t: Throwable) {
            _state.value = _state.value.copy(message = "创建合成记录失败：${t.message ?: t.javaClass.simpleName}")
        }
    }

    private suspend fun proceedInner(onCreated: (Long) -> Unit) {
        val s = c.session
        val chosen = _state.value.candidates.firstOrNull { it.wav.uri == _state.value.selectedUri }?.wav ?: return
        val video = s.videoUri ?: return
        s.chosen = chosen
        val id = c.recordRepository.createDraft(
            s.videoName, video, s.videoDurationMs, 0, System.currentTimeMillis()
        )
        c.recordRepository.setSource(id, chosen.fileName, chosen.uri)
        s.videoStampMs?.let { c.recordRepository.setVideoStamp(id, fmtStamp(it)) }
        onCreated(id)
    }
}
