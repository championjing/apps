package com.mixva.app.ui.screen

import androidx.compose.animation.core.animateIntAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mixva.app.MixVaApp
import com.mixva.app.ui.design.*
import com.mixva.app.ui.theme.M
import com.mixva.app.ui.vm.AlignViewModel
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

enum class PreviewTrack { ORIGINAL, MIC, MIX }

data class AlignUiState(
    val offsetMs: Int = 0,
    val confidence: Double = 0.0,
    val needsRefine: Boolean = true,
    val track: PreviewTrack = PreviewTrack.MIX,
    val refWave: List<Float> = emptyList(),
    val micWave: List<Float> = emptyList(),
    val loading: Boolean = false,
    val videoName: String = "",
    val micName: String = "",
    val durationMs: Long = 0,
    val playing: Boolean = false,
    val posMs: Long = 0,
    val previewDurationMs: Long = 0,
    val message: String? = null
)

@Composable
fun AlignRoute(recordId: Long, onBack: () -> Unit, onExport: (Long) -> Unit) {
    val app = LocalContext.current.applicationContext as MixVaApp
    val vm = viewModel { AlignViewModel(app.container) }
    val state by vm.state.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(recordId) { vm.load(recordId) }
    AlignScreen(
        state = state,
        onOffset = vm::onOffset,
        onTrack = vm::onTrack,
        onTogglePreview = vm::onTogglePreview,
        onAdopt = vm::onAdopt,
        onExport = {
            scope.launch {
                app.container.recordRepository.updateOffset(recordId, state.offsetMs.toLong())
                onExport(recordId)
            }
        },
        onBack = onBack
    )
}

@Composable
fun AlignScreen(
    state: AlignUiState,
    onOffset: (Int) -> Unit,
    onTrack: (PreviewTrack) -> Unit,
    onTogglePreview: () -> Unit,
    onAdopt: () -> Unit,
    onExport: () -> Unit,
    onBack: () -> Unit
) {
    var target by remember { mutableIntStateOf(if (state.loading) 20 else 100) }
    LaunchedEffect(state.loading) { target = if (state.loading) 62 else 100 }
    val animated by animateIntAsState(target, label = "align-progress")

    MixScreen(
        title = "波形对齐", step = 3, onBack = onBack,
        bottom = { MixButton("下一步：导出设置", enabled = !state.needsRefine) { onExport() } }
    ) {
        Eyebrow("STEP 03")
        PageTitle("波形对齐")
        Lede(
            if (state.micName.isBlank()) "正在读取两条音轨…"
            else "已匹配 ${state.micName}。文件名给出粗偏移，波形比对把它精修到毫秒。"
        )

        if (state.message == null) {
            StatusCard(
                text = if (state.loading) "正在比对两条音轨" else "对齐完成",
                pct = animated, busy = state.loading,
                hint = if (state.loading) "窗口显示开头 20 秒，下方内录音轨当前还带着时间差"
                else "波形互相关完成，可试听或微调偏移"
            )
        } else {
            MixCard(padding = 14.dp) { Hint(state.message, color = M.Ink) }
        }

        Column(Modifier.padding(top = 6.dp)) {
            WaveBlock("视频原声 · 参考轨", "AAC 48 kHz", state.refWave, M.WaveRef)
            WaveBlock("发射端内录", state.micName.ifBlank { "WAV" }, state.micWave, M.WaveInt)
            Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                listOf("0 s", "5 s", "10 s", "15 s", "20 s").forEach {
                    Mono(it, size = 10f, color = M.Muted)
                }
            }
        }
        Spacer(Modifier.height(14.dp))

        if (!state.loading && state.confidence > 0.0) {
            MixCard {
                Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.Bottom) {
                    Text("检测到的偏移", Modifier.weight(1f), color = M.Muted, fontSize = 12.sp)
                    Mono(fmtOffset(state.offsetMs.toLong()), size = 22f, color = M.Accent, weight = FontWeight.SemiBold)
                }
                Mono(
                    "波形互相关精修 · 内录${if (state.offsetMs >= 0) "晚" else "早"}开始 ${"%.3f".format(kotlin.math.abs(state.offsetMs) / 1000.0)} s",
                    size = 11.5f, color = M.Muted
                )
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth().padding(bottom = 7.dp)) {
                    Text("匹配置信度", Modifier.weight(1f), color = M.Muted, fontSize = 11.5.sp)
                    Mono("${pct(state.confidence)}%", size = 11.5f, color = M.Muted)
                }
                ProgressTrack(pct(state.confidence))
                Hint(
                    if (state.needsRefine) "置信度偏低，建议试听或微调后采用当前偏移。"
                    else "内录音轨已按该偏移裁齐，之后与画面同步。",
                    Modifier.padding(top = 12.dp)
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MiniButton("-10 ms") { onOffset(state.offsetMs - 10) }
                    MiniButton("+10 ms") { onOffset(state.offsetMs + 10) }
                    if (state.needsRefine) MiniButton("采用当前偏移", filled = true) { onAdopt() }
                }
            }

            ListenCard(state, onTogglePreview, onTrack)
        }
    }
}

@Composable
private fun MiniButton(text: String, filled: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.height(34.dp).clip(RoundedCornerShape(9.dp))
            .background(if (filled) M.Accent else M.Surface2)
            .border(1.dp, if (filled) M.Accent else M.Line, RoundedCornerShape(9.dp))
            .clickable { onClick() }.padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = if (filled) M.AccentInk else M.Ink, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ListenCard(state: AlignUiState, onToggle: () -> Unit, onTrack: (PreviewTrack) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(bottom = 12.dp).clip(RoundedCornerShape(M.Radius))
            .background(M.Surface).border(1.dp, M.Line, RoundedCornerShape(M.Radius))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(M.Accent)
                .clickable { onToggle() },
            contentAlignment = Alignment.Center
        ) { MixIcon(if (state.playing) MixIconKind.Pause else MixIconKind.Play, 16.dp, M.AccentInk) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("试听对齐片段", Modifier.weight(1f), color = M.Ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Mono(
                    fmtDuration(state.posMs) + " / " + fmtDuration(state.previewDurationMs),
                    size = 10.5f, color = M.Muted
                )
            }
            Spacer(Modifier.height(7.dp))
            ProgressTrack(
                if (state.previewDurationMs > 0) (state.posMs * 100 / state.previewDurationMs).toInt() else 0,
                height = 3.dp
            )
            Spacer(Modifier.height(9.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TrackChip("原声", state.track == PreviewTrack.ORIGINAL) { onTrack(PreviewTrack.ORIGINAL) }
                TrackChip("内录", state.track == PreviewTrack.MIC) { onTrack(PreviewTrack.MIC) }
                TrackChip("合成", state.track == PreviewTrack.MIX) { onTrack(PreviewTrack.MIX) }
            }
        }
    }
}

@Composable
private fun TrackChip(text: String, on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.height(24.dp).clip(RoundedCornerShape(999.dp))
            .background(if (on) M.AccentSoft else M.Surface2)
            .border(1.dp, if (on) M.Accent else M.Line, RoundedCornerShape(999.dp))
            .clickable { onClick() }.padding(horizontal = 9.dp),
        contentAlignment = Alignment.Center
    ) { Text(text, color = if (on) M.Accent else M.Muted, fontSize = 10.5.sp) }
}
