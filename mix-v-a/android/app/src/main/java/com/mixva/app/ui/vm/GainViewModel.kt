package com.mixva.app.ui.vm

import android.content.Context
import android.util.Log
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.mixva.app.AppContainer
import com.mixva.app.domain.export.ExportCommand
import com.mixva.app.domain.gain.GainExportCommand
import com.mixva.app.domain.gain.GainExportInput
import com.mixva.app.domain.gain.GainExportOutcome
import com.mixva.app.domain.gain.GainMath
import com.mixva.app.domain.gain.GainPreset
import com.mixva.app.domain.gain.LoudnessReport
import com.mixva.app.data.db.entity.GainRecordEntity
import com.mixva.app.ui.model.displayName
import com.mixva.app.ui.util.probeVideoMeta
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

sealed interface GainPreviewUi {
    data object Idle : GainPreviewUi
    data object Building : GainPreviewUi
    data class Ready(val path: String) : GainPreviewUi
    data class Failed(val message: String) : GainPreviewUi
}

data class GainUiState(
    val videoUri: String? = null,
    val videoName: String = "",
    val inputReady: Boolean = false,
    val durationMs: Long = 0,
    val analyzing: Boolean = false,
    val analysisStep: Int = 0,
    val analysisTotal: Int = 0,
    val report: LoudnessReport? = null,
    val preset: GainPreset = GainPreset.ORAL,
    val gainDb: Double = 0.0,
    val preview: GainPreviewUi = GainPreviewUi.Idle,
    val exporting: Boolean = false,
    val exportPct: Int = 0,
    val result: GainExportOutcome? = null,
    val error: String? = null,
    val noAudio: Boolean = false
) {
    val ready: Boolean
        get() = videoUri != null && inputReady && durationMs > 0 && !analyzing && !noAudio && !exporting
}

class GainViewModel(private val c: AppContainer, private val ctx: Context) : ViewModel() {
    private val _state = MutableStateFlow(GainUiState())
    val state: StateFlow<GainUiState> = _state

    private var previewFile: File? = null
    private var pickJob: Job? = null
    private var previewJob: Job? = null
    private var exportJob: Job? = null

    fun pick(uri: Uri) {
        pickJob?.cancel()
        resetInternal()
        pickJob = viewModelScope.launch {
        val name = displayName(ctx, uri)
        _state.value = GainUiState(videoUri = uri.toString(), videoName = name)
        val meta = probeVideoMeta(ctx, uri)
        if (meta == null) {
            _state.update { it.copy(error = "无法读取视频信息") }
            return@launch
        }
        if (!meta.hasAudio) {
            _state.update { it.copy(durationMs = meta.durationMs, noAudio = true, error = "视频没有音轨") }
            return@launch
        }
        val input = withContext(Dispatchers.IO) { resolveInput(uri) }
        if (input == null) {
            _state.update { it.copy(error = "无法读取视频文件") }
            return@launch
        }
        _state.update {
            it.copy(
                durationMs = meta.durationMs,
                inputReady = true,
                analyzing = true,
                analysisStep = 0,
                analysisTotal = if (meta.durationMs <= 60_000L) 1 else 3,
                error = null
            )
        }
        try {
            val report = c.loudnessAnalyzer.analyze(input, meta.durationMs) { step, total ->
                _state.update { it.copy(analysisStep = step, analysisTotal = total) }
            }
            val gain = GainMath.suggestedGainDb(report.lufs, report.truePeakDbfs, _state.value.preset)
            _state.update {
                it.copy(analyzing = false, report = report, gainDb = gain, error = null)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            _state.update {
                it.copy(
                    analyzing = false,
                    report = null,
                    gainDb = 0.0,
                    error = "无法分析响度，可手动设置增益"
                )
            }
        }
        }
    }

    fun selectPreset(preset: GainPreset) {
        val report = _state.value.report
        val gain = report?.let { GainMath.suggestedGainDb(it.lufs, it.truePeakDbfs, preset) } ?: _state.value.gainDb
        _state.update { it.copy(preset = preset, gainDb = gain) }
        invalidatePreview()
    }

    fun setGain(value: Double) {
        val snapped = ((value * 2).roundToInt() / 2.0).coerceIn(GainMath.MIN_GAIN_DB, GainMath.MAX_GAIN_DB)
        _state.update { it.copy(gainDb = snapped) }
        invalidatePreview()
    }

    fun resetGain() {
        val report = _state.value.report ?: return
        val gain = GainMath.suggestedGainDb(report.lufs, report.truePeakDbfs, _state.value.preset)
        _state.update { it.copy(gainDb = gain) }
        invalidatePreview()
    }

    fun preview() {
        val s = _state.value
        val uri = s.videoUri?.let(Uri::parse) ?: return
        if (s.analyzing || s.exporting || s.durationMs <= 0) return
        previewJob?.cancel()
        _state.update { it.copy(preview = GainPreviewUi.Building) }
        previewJob = viewModelScope.launch {
            val input = resolveInput(uri)
            if (input == null) {
                _state.update { it.copy(preview = GainPreviewUi.Failed("无法读取视频文件，请重新选择")) }
                return@launch
            }
            val out = File(c.gainPreviewDir, "preview_${System.nanoTime()}.mp4")
            val startMs = GainExportCommand.previewStartMs(s.durationMs)
            val args = GainExportCommand.preview(input, s.gainDb, startMs, out.absolutePath)
            var run = c.media.run(args, GainExportCommand.PREVIEW_SECONDS * 1000L) {}
            if (!run.ok) {
                Log.w("GainPreview", "copy preview failed: ${run.error?.take(2000)}")
                out.delete()
                // SAF 参数只能被 FFmpeg 使用一次，重编码前必须重新解析。
                val input2 = resolveInput(uri)
                if (input2 != null) {
                    run = c.media.run(
                        GainExportCommand.previewReencode(input2, s.gainDb, startMs, out.absolutePath),
                        GainExportCommand.PREVIEW_SECONDS * 1000L
                    ) {}
                }
            }
            if (run.ok && out.length() > 0) {
                previewFile?.delete()
                previewFile = out
                _state.update { it.copy(preview = GainPreviewUi.Ready(out.absolutePath)) }
            } else {
                Log.w("GainPreview", "reencode preview failed: ${run.error?.take(2000)}")
                out.delete()
                _state.update { it.copy(preview = GainPreviewUi.Failed("试听片段生成失败，请重试")) }
            }
        }
    }

    fun export() {
        val s = _state.value
        val uri = s.videoUri?.let(Uri::parse)
        if (uri == null) {
            Log.w("GainExport", "export ignored: no video")
            _state.update { it.copy(error = "请先选择视频") }
            return
        }
        if (s.durationMs <= 0 || s.noAudio) {
            Log.w("GainExport", "export ignored: duration=${s.durationMs} noAudio=${s.noAudio}")
            _state.update { it.copy(error = "视频信息不完整，请重新选择") }
            return
        }
        Log.d("GainExport", "start gain=${s.gainDb} duration=${s.durationMs} uri=$uri")
        exportJob?.cancel()
        _state.update { it.copy(exporting = true, exportPct = 0, result = null, error = null) }
        exportJob = viewModelScope.launch {
            try {
                // 每次导出都重新解析 SAF 参数，旧的 SAF id 已被 FFmpeg 关闭。
                val input = resolveInput(uri)
                if (input == null) {
                    _state.update { it.copy(exporting = false, error = "无法读取视频文件，请重新选择") }
                    return@launch
                }
                val outcome = c.gainExportUseCase.export(
                    GainExportInput(
                        inputPath = input,
                        durationMs = s.durationMs,
                        videoBaseName = ExportCommand.baseName(s.videoName),
                        gainDb = s.gainDb
                    )
                ) { pct -> _state.update { it.copy(exportPct = pct) } }
                when (outcome) {
                    is GainExportOutcome.Saved -> {
                        previewFile?.delete()
                        previewFile = null
                        runCatching {
                            c.gainRecordRepository.add(
                                GainRecordEntity(
                                    fileName = outcome.displayName,
                                    albumUri = outcome.albumUri,
                                    sourceName = s.videoName,
                                    durationMs = s.durationMs,
                                    gainDb = s.gainDb,
                                    preset = s.preset.name,
                                    lufs = s.report?.lufs,
                                    truePeakDbfs = s.report?.truePeakDbfs,
                                    sizeBytes = outcome.sizeBytes,
                                    createdAt = System.currentTimeMillis()
                                )
                            )
                        }.onFailure { Log.w("GainExport", "save history failed", it) }
                        _state.update {
                            it.copy(exporting = false, exportPct = 100, result = outcome, preview = GainPreviewUi.Idle)
                        }
                    }
                    is GainExportOutcome.SaveFailed -> {
                        _state.update { it.copy(exporting = false, result = outcome) }
                    }
                    is GainExportOutcome.Failed -> {
                        Log.w("GainExport", "export failed: ${outcome.message.take(800)}")
                        _state.update { it.copy(exporting = false, error = "导出失败，请重试") }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e("GainExport", "export crashed", t)
                _state.update { it.copy(exporting = false, error = "导出失败，请重试") }
            }
        }
    }

    fun reset() {
        resetInternal()
    }

    private fun resetInternal() {
        pickJob?.cancel()
        previewJob?.cancel()
        exportJob?.cancel()
        previewFile?.delete()
        previewFile = null
        _state.value = GainUiState()
    }

    private fun invalidatePreview() {
        previewJob?.cancel()
        previewFile?.delete()
        previewFile = null
        _state.update { it.copy(preview = GainPreviewUi.Idle) }
    }

    private suspend fun resolveInput(uri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching { FFmpegKitConfig.getSafParameterForRead(ctx, uri) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.let { return@withContext it }
        c.pathResolver.videoPath(uri.toString())
    }
}
