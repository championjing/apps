package com.mixva.app.ui.screen

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.mixva.app.MixVaApp
import com.mixva.app.domain.gain.GainExportOutcome
import com.mixva.app.domain.gain.GainMath
import com.mixva.app.ui.component.GainPanel
import com.mixva.app.ui.design.*
import com.mixva.app.ui.theme.M
import com.mixva.app.ui.util.contentUriFor
import com.mixva.app.ui.util.openVideo
import com.mixva.app.ui.util.shareVideoUri
import com.mixva.app.ui.vm.GainPreviewUi
import com.mixva.app.ui.vm.GainViewModel

@Composable
fun GainRoute(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as MixVaApp
    val vm = viewModel { GainViewModel(app.container, ctx.applicationContext) }
    val state by vm.state.collectAsState()

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        vm.pick(uri)
    }

    MixScreen(
        title = "音频调整", onBack = onBack,
        bottom = {
            when {
                state.exporting -> Column(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.Bottom) {
                        Text(
                            if (state.exportPct < 10) "正在处理音轨" else "正在导出",
                            Modifier.weight(1f), color = M.Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold
                        )
                        Mono("${state.exportPct}%", size = 12f, color = M.Accent, weight = FontWeight.SemiBold)
                    }
                    ProgressTrack(state.exportPct)
                }
                state.result is GainExportOutcome.Saved -> MixButton("再处理一条") {
                    vm.reset()
                    picker.launch(arrayOf("video/*"))
                }
                state.result is GainExportOutcome.SaveFailed -> MixButton("重试导出") { vm.export() }
                state.noAudio -> MixButton("视频没有音轨", enabled = false) {}
                state.analyzing -> MixButton("正在分析响度…", enabled = false) {}
                state.videoUri == null -> MixButton("选择视频") { picker.launch(arrayOf("video/*")) }
                else -> {
                    if (state.error != null && state.result !is GainExportOutcome.Saved) {
                        Hint(state.error!!, Modifier.padding(bottom = 8.dp), color = M.Accent)
                    }
                    MixButton("导出到相册", enabled = !state.analyzing && !state.exporting) { vm.export() }
                }
            }
        }
    ) {
        AssetCard(
            kicker = "视频 · 原声",
            value = if (state.videoName.isBlank()) "从相册选择视频" else state.videoName,
            sub = when {
                state.durationMs > 0 -> "${fmtDuration(state.durationMs)} · 仅调整音量"
                else -> "从相册选择视频"
            },
            ready = state.videoUri != null, emptyBadge = "待选择", readyBadge = "已选择",
            onClick = { picker.launch(arrayOf("video/*")) }
        )

        when (val result = state.result) {
            is GainExportOutcome.Saved -> SavedCard(
                name = result.displayName,
                sizeBytes = result.sizeBytes,
                onOpen = { openVideo(ctx, result.albumUri) },
                onShare = { shareVideoUri(ctx, result.albumUri) }
            )
            is GainExportOutcome.SaveFailed -> MixCard {
                FieldLabel("保存到相册失败")
                Hint(result.message, color = M.Ink)
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.weight(1f)) {
                        MixButton("重试", primary = false) { vm.export() }
                    }
                    Box(Modifier.weight(1f)) {
                        MixButton("分享文件") {
                            shareVideoUri(ctx, contentUriFor(ctx, result.localPath).toString())
                        }
                    }
                }
            }
            else -> {
                if (state.videoUri != null) {
                    GainPanel(
                        report = state.report,
                        gainDb = state.gainDb,
                        preset = state.preset,
                        analyzing = state.analyzing,
                        step = state.analysisStep,
                        total = state.analysisTotal,
                        preview = state.preview,
                        onPreset = vm::selectPreset,
                        onGain = vm::setGain,
                        onReset = vm::resetGain,
                        onPreview = vm::preview
                    )
                    when (val p = state.preview) {
                        is GainPreviewUi.Building -> MixCard(padding = 14.dp) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("正在生成 10 秒试听…", Modifier.weight(1f), color = M.Ink, fontSize = 12.sp)
                                Mono("${GainMath.gainText(state.gainDb)}", size = 11f, color = M.Accent)
                            }
                        }
                        is GainPreviewUi.Ready -> GainPreviewCard(p.path)
                        is GainPreviewUi.Failed -> Hint(p.message, color = M.Accent)
                        else -> Unit
                    }
                }
            }
        }

    }
}

@Composable
private fun SavedCard(
    name: String,
    sizeBytes: Long,
    onOpen: () -> Unit,
    onShare: () -> Unit
) {
    MixCard(padding = 18.dp) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.size(50.dp).clip(CircleShape).background(M.AccentSoft),
                contentAlignment = Alignment.Center
            ) { MixIcon(MixIconKind.Check, 24.dp, M.Accent) }
            Spacer(Modifier.height(12.dp))
            Text("已保存到相册", color = M.Ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(
                name, color = M.Ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
            )
            Spacer(Modifier.height(4.dp))
            Mono(fmtMb(sizeBytes), size = 11f, color = M.Muted)
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f)) { MixButton("打开成片", primary = false, onClick = onOpen) }
                Box(Modifier.weight(1f)) { MixButton("分享", onClick = onShare) }
            }
        }
    }
}

@Composable
private fun GainPreviewCard(path: String) {
    val ctx = LocalContext.current
    val exo = remember(path) {
        ExoPlayer.Builder(ctx).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(java.io.File(path))))
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(path) { onDispose { exo.release() } }
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(M.Radius))
                .background(Color.Black)
        ) {
            AndroidView(
                factory = { c ->
                    PlayerView(c).apply {
                        player = exo
                        useController = true
                        setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                        setBackgroundColor(android.graphics.Color.BLACK)
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}
