package com.mixva.app.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mixva.app.AppContainer
import com.mixva.app.domain.align.AlignOutcome
import com.mixva.app.domain.preview.PreviewClips
import com.mixva.app.domain.preview.PreviewController
import com.mixva.app.ui.screen.AlignUiState
import com.mixva.app.ui.screen.PreviewTrack
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

class AlignViewModel(private val c: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(AlignUiState())
    val state: StateFlow<AlignUiState> = _state
    private val preview = PreviewController(viewModelScope) { offset -> rebuild(offset) }
    private var videoPath: String? = null
    private var micPath: String? = null
    private var clips: PreviewClips? = null

    fun load(recordId: Long) = viewModelScope.launch {
        try { loadInner(recordId) } catch (t: Throwable) {
            _state.value = _state.value.copy(loading = false, message = "音频处理失败：${t.message ?: t.javaClass.simpleName}")
        }
    }

    private suspend fun loadInner(recordId: Long) {
        _state.value = _state.value.copy(loading = true, message = null)
        val record = c.recordRepository.recordById(recordId)
        if (record == null) { _state.value = _state.value.copy(loading = false, message = "记录不存在"); return }
        val v = c.pathResolver.videoPath(record.videoUri)
        val m = c.pathResolver.cacheMicPath(record.sourceUri)
        videoPath = v; micPath = m
        if (v == null) { _state.value = _state.value.copy(loading = false, message = "无法读取视频"); return }
        if (m == null) { _state.value = _state.value.copy(loading = false, message = "请重新选择内录 WAV"); return }
        val duration = c.media.probe(v)?.durationMs ?: record.durationMs
        val refWave = waveOf(c.pcm.extract(v, 0, 20_000))
        val micWave = waveOf(c.pcm.extract(m, 0, 20_000))
        when (val out = c.alignCoordinator.align(v, m, duration)) {
            is AlignOutcome.Ok -> _state.value = _state.value.copy(
                offsetMs = out.offsetMs, confidence = out.confidence, needsRefine = false,
                refWave = refWave, micWave = micWave, loading = false,
                videoName = record.fileName, micName = record.sourceWav ?: "", durationMs = duration
            )
            is AlignOutcome.NeedsRefine -> _state.value = _state.value.copy(
                offsetMs = out.offsetMs, confidence = out.confidence, needsRefine = true,
                refWave = refWave, micWave = micWave, loading = false,
                videoName = record.fileName, micName = record.sourceWav ?: "", durationMs = duration
            )
            AlignOutcome.NoVideoAudio -> _state.value = _state.value.copy(
                offsetMs = 0, confidence = 0.0, needsRefine = true,
                refWave = refWave, micWave = micWave, loading = false,
                message = "视频无音轨，请手动对齐"
            )
            AlignOutcome.NoOverlap -> _state.value = _state.value.copy(
                refWave = refWave, micWave = micWave, loading = false, message = "内录与视频时间不重叠"
            )
            AlignOutcome.DecodeFailed -> _state.value = _state.value.copy(
                loading = false, message = "音频解码失败"
            )
        }
        rebuild(_state.value.offsetMs)
    }

    fun onOffset(ms: Int) {
        _state.value = _state.value.copy(offsetMs = ms)
        preview.onOffsetChanged(ms)
    }

    fun onTrack(t: PreviewTrack) {
        _state.value = _state.value.copy(track = t)
        playCurrent()
    }

    fun onTogglePreview() {
        if (_state.value.playing) {
            c.player.pause()
            ticker?.cancel()
            _state.value = _state.value.copy(playing = false)
        } else {
            playCurrent()
        }
    }

    fun onAdopt() { _state.value = _state.value.copy(needsRefine = false) }

    fun onExport(recordId: Long, saveOffset: (Int) -> Unit) {
        saveOffset(_state.value.offsetMs)
    }

    private fun rebuild(offset: Int) {
        val v = videoPath ?: return
        val m = micPath ?: return
        viewModelScope.launch {
            clips = c.previewUseCase.build(v, m, offset, 0)
            playCurrent()
        }
    }

    private fun playCurrent() {
        val path = when (_state.value.track) {
            PreviewTrack.ORIGINAL -> clips?.original
            PreviewTrack.MIC -> clips?.mic
            PreviewTrack.MIX -> clips?.mixed
        } ?: return
        c.player.play(path)
        _state.value = _state.value.copy(playing = true, posMs = 0)
        startTicker()
    }

    private var ticker: Job? = null

    private fun startTicker() {
        ticker?.cancel()
        ticker = viewModelScope.launch {
            while (isActive) {
                val pos = c.player.positionMs
                val dur = c.player.durationMs
                _state.value = _state.value.copy(posMs = pos, previewDurationMs = dur)
                if (dur > 0 && pos >= dur) {
                    _state.value = _state.value.copy(playing = false)
                    break
                }
                delay(200)
            }
        }
    }

    private fun waveOf(samples: ShortArray?): List<Float> {
        if (samples == null || samples.isEmpty()) return emptyList()
        val buckets = 240
        val step = (samples.size / buckets).coerceAtLeast(1)
        return (0 until buckets).map { b ->
            var max = 0
            for (i in b * step until minOf((b + 1) * step, samples.size)) max = maxOf(max, abs(samples[i].toInt()))
            max / 32768f
        }
    }

    override fun onCleared() {
        ticker?.cancel()
        preview.cancel()
        c.previewUseCase.clear()
        c.player.pause()
        super.onCleared()
    }
}
