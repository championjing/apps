package com.mixva.app.ui.screen

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.mixva.app.MixVaApp
import com.mixva.app.ui.design.*
import com.mixva.app.ui.theme.M
import com.mixva.app.ui.vm.AlignViewModel
import com.mixva.app.worker.ExportWorker
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.roundToInt

enum class PreviewTrack { ORIGINAL, MIC, MIX }

data class AlignUiState(
    val offsetMs: Int = 0,
    val confidence: Double = 0.0,
    val needsRefine: Boolean = true,
    val track: PreviewTrack = PreviewTrack.MIX,
    val refWave: List<Float> = emptyList(),
    val micWave: List<Float> = emptyList(),
    val refWaveMs: Long = 0,
    val micWaveMs: Long = 0,
    val refVolume: Float = 1f,
    val micVolume: Float = 1f,
    val loading: Boolean = false,
    val videoName: String = "",
    val videoPath: String = "",
    val micName: String = "",
    val durationMs: Long = 0,
    val playing: Boolean = false,
    val playToken: Int = 0,
    val posMs: Long = 0,
    val previewDurationMs: Long = 0,
    val message: String? = null
)

data class ExportUi(
    val running: Boolean = false,
    val pct: Int = 0,
    val failed: Boolean = false
)

@Composable
fun AlignRoute(recordId: Long, onBack: () -> Unit, onDone: (Long) -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as MixVaApp
    val vm = viewModel { AlignViewModel(app.container) }
    val state by vm.state.collectAsState()
    val scope = rememberCoroutineScope()
    val workName = remember(recordId) { ExportWorker.uniqueName(recordId) }
    val infos by WorkManager.getInstance(ctx)
        .getWorkInfosForUniqueWorkFlow(workName).collectAsState(initial = emptyList())
    val info = infos.firstOrNull()
    val succeeded = info?.state == WorkInfo.State.SUCCEEDED
    val failed = info?.state == WorkInfo.State.FAILED || info?.state == WorkInfo.State.CANCELLED
    val running = info != null && (
        info.state == WorkInfo.State.ENQUEUED ||
            info.state == WorkInfo.State.RUNNING ||
            info.state == WorkInfo.State.BLOCKED
        )
    val raw = info?.progress?.getInt(ExportWorker.KEY_PROGRESS, 0) ?: 0

    LaunchedEffect(recordId) { vm.load(recordId) }
    LaunchedEffect(succeeded) { if (succeeded) onDone(recordId) }

    AlignScreen(
        state = state,
        onOffset = vm::onOffset,
        onRefVolume = vm::onRefVolume,
        onMicVolume = vm::onMicVolume,
        onTrack = vm::onTrack,
        onTogglePreview = vm::onTogglePreview,
        onPlayFromStart = vm::onPlayFromStart,
        export = ExportUi(running = running, pct = raw, failed = failed),
        onStartExport = {
            scope.launch {
                app.container.recordRepository.updateOffset(recordId, state.offsetMs.toLong())
                WorkManager.getInstance(ctx).enqueueUniqueWork(
                    workName, ExistingWorkPolicy.REPLACE,
                    ExportWorker.request(recordId, null)
                )
            }
        },
        onBack = onBack
    )
}

@Composable
fun AlignScreen(
    state: AlignUiState,
    onOffset: (Int) -> Unit,
    onRefVolume: (Float) -> Unit,
    onMicVolume: (Float) -> Unit,
    onTrack: (PreviewTrack) -> Unit,
    onTogglePreview: () -> Unit,
    onPlayFromStart: () -> Unit,
    export: ExportUi,
    onStartExport: () -> Unit,
    onBack: () -> Unit
) {
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = fullscreen) { fullscreen = false }
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val prevOrientation = remember(activity) {
        activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    LaunchedEffect(fullscreen) {
        activity?.requestedOrientation =
            if (fullscreen) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else prevOrientation
        val window = activity?.window
        if (window != null) {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            if (fullscreen) {
                controller.hide(WindowInsetsCompat.Type.systemBars())
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            activity?.requestedOrientation = prevOrientation
            activity?.window?.let { window ->
                WindowCompat.getInsetsController(window, window.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        MixScreen(
            title = "波形对齐", step = 2, onBack = onBack,
            bottom = {
                when {
                    export.running -> Column(Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.Bottom) {
                            Text(
                                if (export.pct < 12) "正在复制视频流" else "正在写入内录音轨",
                                Modifier.weight(1f), color = M.Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold
                            )
                            Mono("${export.pct}%", size = 12f, color = M.Accent, weight = FontWeight.SemiBold)
                        }
                        ProgressTrack(export.pct)
                        Hint("画面保持原始编码，只写入对齐后的内录音轨", Modifier.padding(top = 8.dp))
                    }
                    export.failed -> MixButton("生成失败 · 重试") { onStartExport() }
                    else -> MixButton(
                        "生成新视频",
                        enabled = !state.loading && state.micName.isNotBlank() && state.videoPath.isNotBlank()
                    ) { onStartExport() }
                }
            }
        ) {
            Eyebrow("STEP 02")
            PageTitle("波形对齐")
            Lede(
                if (state.micName.isBlank()) "正在读取两条音轨…"
                else "已匹配 ${state.micName}。先试听原声 / 内录 / 合成，再生成新视频。"
            )

            if (state.message == null) {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 12.dp).clip(RoundedCornerShape(M.Radius))
                        .background(M.Surface).border(1.dp, M.Line, RoundedCornerShape(M.Radius))
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(M.Accent))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (state.loading) "正在比对两条音轨"
                        else "对齐完成 · 置信度 ${pct(state.confidence)}%",
                        Modifier.weight(1f), color = M.Ink, fontSize = 11.5.sp
                    )
                    Mono(fmtOffset(state.offsetMs.toLong()), size = 12f, color = M.Accent, weight = FontWeight.SemiBold)
                }
            } else {
                MixCard(padding = 14.dp) { Hint(state.message, color = M.Ink) }
            }

            WaveEditor(
                state = state,
                onOffset = onOffset,
                onRefVolume = onRefVolume,
                onMicVolume = onMicVolume,
                onTrack = onTrack,
                onTogglePreview = onTogglePreview,
                onPlayFromStart = onPlayFromStart,
                onFullscreen = { fullscreen = true }
            )
        }

        if (fullscreen) {
            AlignFullscreen(
                state = state,
                onOffset = onOffset,
                onTogglePreview = onTogglePreview,
                onPlayFromStart = onPlayFromStart,
                onExit = { fullscreen = false }
            )
        }
    }
}

private const val WAVE_WINDOW_MS = 5_000f

private val PlayheadRed = Color(0xFFE53935)

@Composable
private fun WaveEditor(
    state: AlignUiState,
    onOffset: (Int) -> Unit,
    onRefVolume: (Float) -> Unit,
    onMicVolume: (Float) -> Unit,
    onTrack: (PreviewTrack) -> Unit,
    onTogglePreview: () -> Unit,
    onPlayFromStart: () -> Unit,
    onFullscreen: () -> Unit
) {
    var advanced by rememberSaveable { mutableStateOf(false) }
    MixCard(padding = 14.dp) {
        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("拖动内录波形可前后微调偏移", Modifier.weight(1f), color = M.Muted, fontSize = 11.5.sp)
            IconBtn(if (state.playing) MixIconKind.Pause else MixIconKind.Play, M.Accent, onTogglePreview)
            Spacer(Modifier.width(6.dp))
            IconBtn(MixIconKind.Restart, M.Ink, onPlayFromStart)
            Spacer(Modifier.width(6.dp))
            ExpandChip("横屏全屏", onFullscreen)
        }
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TrackChip("原声", state.track == PreviewTrack.ORIGINAL) { onTrack(PreviewTrack.ORIGINAL) }
            TrackChip("内录", state.track == PreviewTrack.MIC) { onTrack(PreviewTrack.MIC) }
            TrackChip("合成", state.track == PreviewTrack.MIX) { onTrack(PreviewTrack.MIX) }
        }
        WaveCanvas(
            state = state,
            offsetMs = state.offsetMs,
            onOffset = onOffset,
            playheadMs = state.posMs,
            modifier = Modifier.fillMaxWidth().height(168.dp)
        )
        TimeAxis()
        Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Mono(
                fmtDuration(state.posMs) + " / " + fmtDuration(state.previewDurationMs),
                Modifier.weight(1f), size = 10.5f, color = M.Muted
            )
            Mono(
                "原声 ${pct(state.refVolume.toDouble())}% · 内录 ${pct(state.micVolume.toDouble())}%",
                size = 10.5f, color = M.Muted
            )
        }
        Spacer(Modifier.height(8.dp))
        ProgressTrack(
            if (state.previewDurationMs > 0) (state.posMs * 100 / state.previewDurationMs).toInt() else 0,
            height = 3.dp
        )
        Hint("合成前先试听 12 秒片段，确认口型与声音同步再生成。", Modifier.padding(top = 8.dp))
        Spacer(Modifier.height(4.dp))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { advanced = !advanced }
                .padding(vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "高级调整", Modifier.weight(1f),
                color = if (advanced) M.Accent else M.Muted, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold
            )
            Box(Modifier.rotate(if (advanced) 180f else 0f)) {
                MixIcon(MixIconKind.Chevron, 13.dp, if (advanced) M.Accent else M.Muted)
            }
        }
        if (advanced) {
            OffsetFineTune(state.offsetMs, onOffset)
            Spacer(Modifier.height(4.dp))
            VolumeRow("原声音量", state.refVolume, M.WaveRef, onRefVolume)
            VolumeRow("内录音量", state.micVolume, M.WaveInt, onMicVolume)
        }
    }
}

@Composable
private fun AlignFullscreen(
    state: AlignUiState,
    onOffset: (Int) -> Unit,
    onTogglePreview: () -> Unit,
    onPlayFromStart: () -> Unit,
    onExit: () -> Unit
) {
    Box(Modifier.fillMaxSize().background(M.Bg)) {
        Column(
            Modifier.fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "拖动内录波形对齐", Modifier.weight(1f),
                    color = M.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold
                )
                Mono(fmtOffset(state.offsetMs.toLong()), size = 13f, color = M.Accent, weight = FontWeight.SemiBold)
                Spacer(Modifier.width(12.dp))
                IconBtn(if (state.playing) MixIconKind.Pause else MixIconKind.Play, M.Accent, onTogglePreview)
                Spacer(Modifier.width(6.dp))
                IconBtn(MixIconKind.Restart, M.Ink, onPlayFromStart)
                Spacer(Modifier.width(6.dp))
                ExpandChip("退出全屏", onExit)
            }
            Row(
                Modifier.fillMaxWidth().weight(1f),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                VideoPane(
                    path = state.videoPath,
                    playing = state.playing,
                    positionMs = state.posMs,
                    playToken = state.playToken,
                    modifier = Modifier.weight(1f).fillMaxHeight()
                )
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    WaveCanvas(
                        state = state,
                        offsetMs = state.offsetMs,
                        onOffset = onOffset,
                        playheadMs = state.posMs,
                        modifier = Modifier.fillMaxWidth().weight(1f)
                    )
                    TimeAxis()
                }
            }
        }
    }
}

@Composable
private fun IconBtn(kind: MixIconKind, tint: Color, onClick: () -> Unit) {
    Box(
        Modifier.size(30.dp).clip(RoundedCornerShape(8.dp))
            .background(M.Surface2).border(1.dp, M.Line, RoundedCornerShape(8.dp))
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) { MixIcon(kind, 14.dp, tint) }
}

@Composable
private fun WaveCanvas(
    state: AlignUiState,
    offsetMs: Int,
    onOffset: (Int) -> Unit,
    playheadMs: Long,
    modifier: Modifier = Modifier
) {
    var widthPx by remember { mutableIntStateOf(1) }
    var dragPx by remember { mutableFloatStateOf(0f) }
    val widthState by rememberUpdatedState(widthPx)
    val offsetState by rememberUpdatedState(offsetMs)

    fun pxToMs(px: Float, width: Int): Int =
        if (width <= 0) 0 else (px / width * WAVE_WINDOW_MS).roundToInt()

    val effOffset = offsetMs + pxToMs(dragPx, widthPx)

    Box(
        modifier
            .clip(RoundedCornerShape(M.RadiusMini))
            .background(M.Surface2)
            .border(1.dp, M.Line, RoundedCornerShape(M.RadiusMini))
            .onSizeChanged { widthPx = it.width }
            .pointerInput(widthPx) {
                detectDragGestures(
                    onDragStart = { dragPx = 0f },
                    onDrag = { change, amount -> change.consume(); dragPx += amount.x },
                    onDragEnd = {
                        val d = pxToMs(dragPx, widthState)
                        dragPx = 0f
                        if (d != 0) onOffset(offsetState + d)
                    },
                    onDragCancel = { dragPx = 0f }
                )
            }
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val gap = 12.dp.toPx()
            val trackH = (size.height - gap) / 2f
            val amp = trackH / 2f - 5.dp.toPx()
            val refMid = trackH / 2f
            val micMid = trackH + gap + trackH / 2f

            // 每 0.25s 一条细线，整秒加深，便于目测对齐
            val divisions = 20
            for (i in 0..divisions) {
                val gx = size.width * i / divisions
                val major = i % 4 == 0
                drawLine(
                    M.Accent.copy(alpha = if (major) 0.45f else 0.18f),
                    Offset(gx, 0f),
                    Offset(gx, size.height),
                    if (major) 1.5.dp.toPx() else 0.8.dp.toPx()
                )
            }

            drawLine(M.Line, Offset(0f, refMid), Offset(size.width, refMid), 1.dp.toPx())
            drawLine(M.Line, Offset(0f, micMid), Offset(size.width, micMid), 1.dp.toPx())
            drawWave(state.refWave, state.refWaveMs, 0f, refMid, amp, M.WaveRef)
            drawWave(state.micWave, state.micWaveMs, effOffset.toFloat(), micMid, amp, M.WaveInt)

            // 红色播放头随试听位置前进
            if (playheadMs in 0..WAVE_WINDOW_MS.toLong()) {
                val px = (playheadMs / WAVE_WINDOW_MS) * size.width
                drawLine(
                    PlayheadRed, Offset(px, 0f), Offset(px, size.height), 2.dp.toPx()
                )
            }
        }
        Text("原声", Modifier.align(Alignment.TopStart).padding(6.dp), color = M.Muted, fontSize = 10.sp)
        Text("内录", Modifier.align(Alignment.BottomStart).padding(6.dp), color = M.Accent, fontSize = 10.sp)
        Mono(
            fmtOffset(effOffset.toLong()),
            Modifier.align(Alignment.TopEnd).padding(6.dp),
            size = 11f, color = M.Accent, weight = FontWeight.SemiBold
        )
    }
}

@OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun VideoPane(
    path: String,
    playing: Boolean,
    positionMs: Long,
    playToken: Int,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val player = remember(path) { androidx.media3.exoplayer.ExoPlayer.Builder(context).build() }

    DisposableEffect(player, path) {
        if (path.isNotBlank()) {
            player.setMediaItem(androidx.media3.common.MediaItem.fromUri(Uri.fromFile(File(path))))
            player.prepare()
            player.volume = 0f
        }
        onDispose { player.release() }
    }
    LaunchedEffect(playToken) {
        player.seekTo(0)
        if (playing) player.play() else player.pause()
    }
    LaunchedEffect(playing) {
        if (playing) player.play() else player.pause()
    }
    LaunchedEffect(positionMs) {
        if (playing) {
            val drift = player.currentPosition - positionMs
            if (drift > 400 || drift < -400) player.seekTo(positionMs)
        }
    }

    Box(
        modifier.clip(RoundedCornerShape(M.Radius)).background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        if (path.isBlank()) {
            Text("视频载入中…", color = Color.White, fontSize = 12.sp)
        } else {
            androidx.compose.ui.viewinterop.AndroidView(
                factory = { ctx ->
                    androidx.media3.ui.PlayerView(ctx).apply {
                        useController = false
                        resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setShutterBackgroundColor(android.graphics.Color.BLACK)
                        this.player = player
                    }
                },
                modifier = Modifier.fillMaxSize(),
                update = { it.player = player }
            )
        }
    }
}

@Composable
private fun TimeAxis() {
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        listOf(0, 1, 2, 3, 4, 5).forEach { Mono("${it}s", size = 9.5f, color = M.Muted) }
    }
}

@Composable
private fun ExpandChip(text: String, onClick: () -> Unit) {
    Box(
        Modifier.height(28.dp).clip(RoundedCornerShape(999.dp))
            .background(M.Surface2).border(1.dp, M.Line, RoundedCornerShape(999.dp))
            .clickable { onClick() }.padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center
    ) { Text(text, color = M.Accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
}

private fun DrawScope.drawWave(
    wave: List<Float>,
    waveMs: Long,
    shiftMs: Float,
    midY: Float,
    amp: Float,
    color: Color
) {
    if (wave.isEmpty() || waveMs <= 0L) return
    val last = wave.lastIndex
    val step = 2.dp.toPx()
    var x = 0f
    while (x <= size.width) {
        val t = x / size.width * WAVE_WINDOW_MS - shiftMs
        if (t in 0f..waveMs.toFloat()) {
            val idx = ((t / waveMs) * last).toInt().coerceIn(0, last)
            val a = wave[idx].coerceIn(0f, 1f) * amp
            if (a > 0.3f) {
                drawLine(color, Offset(x, midY - a), Offset(x, midY + a), 1.5.dp.toPx(), StrokeCap.Round)
            }
        }
        x += step
    }
}

@Composable
private fun VolumeRow(label: String, value: Float, tint: Color, onChange: (Float) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(64.dp), color = M.Muted, fontSize = 11.5.sp)
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = 0f..2f,
            modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(
                thumbColor = tint,
                activeTrackColor = tint,
                inactiveTrackColor = M.Line
            )
        )
        Spacer(Modifier.width(8.dp))
        Mono("${(value * 100).roundToInt()}%", Modifier.width(44.dp), size = 11f, color = M.Ink)
    }
}

@Composable
private fun OffsetFineTune(offsetMs: Int, onOffset: (Int) -> Unit, modifier: Modifier = Modifier) {
    var text by remember { mutableStateOf(offsetMs.toString()) }
    LaunchedEffect(offsetMs) { text = offsetMs.toString() }

    Column(modifier.fillMaxWidth()) {
        Text("毫秒精调", color = M.Muted, fontSize = 11.5.sp)
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(9.dp))
                .background(M.Surface2).border(1.dp, M.Line, RoundedCornerShape(9.dp))
                .padding(horizontal = 14.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BasicTextField(
                    value = text,
                    onValueChange = { input ->
                        val clean = buildString {
                            input.forEachIndexed { i, c ->
                                if (c.isDigit()) append(c)
                                else if (c == '-' && i == 0) append(c)
                            }
                        }
                        text = clean
                        clean.toIntOrNull()?.let { onOffset(it) }
                    },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    textStyle = TextStyle(color = M.Ink, fontSize = 17.sp, fontFamily = FontFamily.Monospace)
                )
                Text("ms", color = M.Muted, fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text("输入正数表示内录晚开始，负数表示内录早开始。", color = M.Muted, fontSize = 10.5.sp)
    }
}

private fun Context.findActivity(): Activity? {
    var ctx = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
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
