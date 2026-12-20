package com.mixva.app.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mixva.app.AppContainer
import com.mixva.app.domain.model.WavCandidate
import com.mixva.app.ui.design.fmtStamp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

data class PrepareCandidate(val wav: WavCandidate, val gapMs: Long?, val score: Int)

data class PrepareUiState(
    val videoUri: String? = null,
    val videoName: String = "",
    val videoDurationMs: Long = 0,
    val videoStampMs: Long? = null,
    val candidates: List<PrepareCandidate> = emptyList(),
    val selectedUri: String? = null,
    val scanning: Boolean = false,
    val message: String? = null,
    val manualCount: Int = 0,
    val folderName: String? = null,
    val folderUri: String? = null
)

class PrepareViewModel(private val c: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(PrepareUiState())
    val state: StateFlow<PrepareUiState> = _state

    fun onVideoPicked(uri: String, name: String, durationMs: Long) {
        _state.value = _state.value.copy(
            videoUri = uri,
            videoName = name,
            videoDurationMs = durationMs,
            videoStampMs = c.timestampParser.parse(name),
            candidates = emptyList(),
            selectedUri = null,
            message = null,
            manualCount = 0,
            folderName = null,
            folderUri = null
        )
    }

    fun setMessage(msg: String?) {
        _state.value = _state.value.copy(message = msg)
    }

    fun scanExternal() {
        if (_state.value.scanning) return
        viewModelScope.launch {
            _state.value = _state.value.copy(scanning = true, message = null)
            val list = withContext(Dispatchers.IO) {
                runCatching { c.wavScanner.scanExternal(c.timestampParser) }.getOrNull()
            }
            _state.value = _state.value.copy(scanning = false)
            if (list == null) {
                _state.value = _state.value.copy(message = "扫描失败，可重试或手动指定内录。")
            } else {
                applyFound(list, "外接存储里没有找到 WAV 文件，换一个来源或手动指定内录。")
            }
        }
    }

    fun scanFolder(treeUri: String, name: String) {
        if (_state.value.scanning) return
        viewModelScope.launch {
            val sticker = _state.value.copy(
                scanning = true, message = null, folderName = name, folderUri = treeUri
            )
            _state.value = sticker
            val list = withContext(Dispatchers.IO) {
                runCatching {
                    c.wavScanner.scanFolder(
                        android.net.Uri.parse(treeUri), c.timestampParser, sticker.videoStampMs
                    )
                }.getOrNull()
            }
            _state.value = _state.value.copy(scanning = false)
            if (list == null) {
                _state.value = _state.value.copy(message = "扫描文件夹失败，可重试或手动选文件。")
            } else {
                applyFound(list, "这个文件夹里没有找到 WAV 文件，换一个文件夹或手动选文件。")
            }
        }
    }

    fun selectManualFiles(list: List<WavCandidate>) {
        if (list.isEmpty()) return
        val candidates = score(list, _state.value.videoStampMs)
        _state.value = _state.value.copy(
            candidates = candidates,
            selectedUri = candidates.firstOrNull()?.wav?.uri,
            message = null,
            manualCount = list.size,
            folderName = null,
            folderUri = null
        )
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
        val s = _state.value
        val chosen = s.candidates.firstOrNull { it.wav.uri == s.selectedUri }?.wav ?: return
        val video = s.videoUri ?: return
        val id = c.recordRepository.createDraft(
            s.videoName, video, s.videoDurationMs, 0, System.currentTimeMillis()
        )
        c.recordRepository.setSource(id, chosen.fileName, chosen.uri)
        s.videoStampMs?.let { c.recordRepository.setVideoStamp(id, fmtStamp(it)) }
        onCreated(id)
    }

    private fun applyFound(list: List<WavCandidate>, emptyMessage: String) {
        if (list.isEmpty()) {
            _state.value = _state.value.copy(
                candidates = emptyList(), selectedUri = null, message = emptyMessage
            )
            return
        }
        val candidates = score(list, _state.value.videoStampMs)
        _state.value = _state.value.copy(
            candidates = candidates,
            selectedUri = candidates.firstOrNull()?.wav?.uri,
            message = null
        )
    }

    private fun score(list: List<WavCandidate>, base: Long?): List<PrepareCandidate> =
        list.map { w ->
            val gap = if (base != null && w.timestampMs != null) w.timestampMs - base else null
            val score = if (gap == null) 0 else (100 - abs(gap) / 1000.0 * 1.25).toInt().coerceIn(5, 100)
            PrepareCandidate(w, gap, score)
        }.sortedWith(compareBy({ it.gapMs == null }, { abs(it.gapMs ?: Long.MAX_VALUE) }))
}
