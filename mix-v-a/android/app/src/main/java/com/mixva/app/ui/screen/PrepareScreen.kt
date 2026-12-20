package com.mixva.app.ui.screen

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mixva.app.MixVaApp
import com.mixva.app.domain.model.WavCandidate
import com.mixva.app.ui.design.*
import com.mixva.app.ui.model.displayName
import com.mixva.app.ui.theme.M
import com.mixva.app.ui.vm.PrepareCandidate
import com.mixva.app.ui.vm.PrepareViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

@Composable
fun PrepareScreen(onBack: () -> Unit, onContinue: (Long) -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as MixVaApp
    val vm = viewModel { PrepareViewModel(app.container) }
    val state by vm.state.collectAsState()
    val scope = rememberCoroutineScope()
    var manualOpen by remember { mutableStateOf(false) }
    var showAll by remember { mutableStateOf(false) }
    LaunchedEffect(state.candidates) { showAll = false }

    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val name = displayName(ctx, uri)
        scope.launch {
            val duration = withContext(Dispatchers.IO) { probeDuration(ctx, uri) }
            vm.onVideoPicked(uri.toString(), name, duration)
            if (hasAudioPermission(ctx)) vm.scanExternal()
        }
    }
    val wavPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        uris.forEach {
            ctx.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val picked = uris.map { u ->
            val name = displayName(ctx, u)
            WavCandidate(name, u.toString(), app.container.timestampParser.parse(name))
        }.distinctBy { it.uri }
        vm.selectManualFiles(picked)
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val name = androidx.documentfile.provider.DocumentFile.fromTreeUri(ctx, uri)?.name
            ?: uri.lastPathSegment.orEmpty()
        vm.scanFolder(uri.toString(), name)
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) vm.scanExternal()
        else vm.setMessage("没有音频读取权限，无法扫描外接存储，可手动指定内录。")
    }

    fun scan() {
        when {
            state.folderUri != null -> vm.scanFolder(state.folderUri!!, state.folderName.orEmpty())
            hasAudioPermission(ctx) -> vm.scanExternal()
            else -> permissionLauncher.launch(requiredAudioPermissions())
        }
    }

    val canContinue = state.videoUri != null && state.candidates.isNotEmpty() && state.selectedUri != null

    MixScreen(
        title = "选择视频", step = 1, onBack = onBack,
        bottom = {
            MixButton(
                when {
                    state.scanning -> "正在扫描内录…"
                    canContinue -> "用这一条继续"
                    state.videoUri == null -> "先选择一条视频"
                    state.folderName != null -> "在文件夹中查找内录"
                    else -> "扫描并匹配内录音轨"
                },
                enabled = !state.scanning && (state.videoUri == null || canContinue || state.candidates.isEmpty())
            ) {
                when {
                    canContinue -> vm.proceed(onContinue)
                    state.videoUri == null -> videoPicker.launch(arrayOf("video/*"))
                    else -> scan()
                }
            }
        }
    ) {
        Eyebrow("STEP 01")
        PageTitle("选视频并匹配内录")
        Lede("选一条视频，按文件名时间戳自动找同一场内录；也可以手动指定文件或文件夹。")

        AssetCard(
            kicker = "原视频 · 小米拍摄",
            value = if (state.videoName.isBlank()) "从相册选择视频" else state.videoName,
            sub = if (state.videoUri == null) "MP4 / MOV，画面原样保留" else "画面原样保留，仅替换音轨",
            ready = state.videoUri != null, emptyBadge = "待选择", readyBadge = "已选择",
            onClick = { videoPicker.launch(arrayOf("video/*")) }
        )

        when {
            state.scanning -> StatusCard(
                text = "正在扫描内录音轨", pct = 62,
                hint = "读取 WAV 文件名里的时间戳，按与视频时间的接近程度排序"
            )
            state.videoUri != null && state.candidates.isNotEmpty() -> {
                Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 10.dp), verticalAlignment = Alignment.Bottom) {
                    SectionLabel("找到 ${state.candidates.size} 条候选", Modifier.weight(1f))
                    Mono("按时间接近度排序", size = 10.5f, color = M.Muted)
                }
                val visible = if (showAll) state.candidates else state.candidates.take(5)
                visible.forEach { c ->
                    PrepareCandidateRow(c, c.wav.uri == state.selectedUri) { vm.choose(c.wav.uri) }
                }
                if (!showAll && state.candidates.size > 5) {
                    TextLink("查看全部 ${state.candidates.size} 条") { showAll = true }
                }
                if (state.manualCount > 0) {
                    Hint("使用手动选定的 ${state.manualCount} 条内录，已按时间接近度排序。")
                }
            }
            state.videoUri != null -> {
                MixCard(padding = 14.dp) {
                    Hint(
                        state.message
                            ?: if (state.folderName != null) "继续时用视频文件名里的时间，在这个文件夹中查找对应 WAV。"
                            else "点下方扫描外接存储中的 WAV，按文件名时间戳配对。"
                    )
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(8.dp))
                .clickable { manualOpen = !manualOpen }.padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("没找到？手动指定内录", Modifier.weight(1f), color = M.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Box(Modifier.rotate(if (manualOpen) 180f else 0f)) {
                MixIcon(MixIconKind.Chevron, 14.dp, M.Accent)
            }
        }
        if (manualOpen) {
            MixCard(padding = 14.dp) {
                Hint(
                    when {
                        state.manualCount > 0 -> "已手动选定 ${state.manualCount} 条内录，会直接使用这些文件。"
                        state.folderName != null -> "已选文件夹：${state.folderName}，继续时按时间戳查找。"
                        else -> "手动选文件或文件夹后，不会再自动扫描外接存储。"
                    }
                )
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.weight(1f)) {
                        MixButton("选择 WAV 文件", primary = false) {
                            wavPicker.launch(arrayOf("audio/*"))
                        }
                    }
                    Box(Modifier.weight(1f)) {
                        MixButton("选择文件夹", primary = false) {
                            folderPicker.launch(null)
                        }
                    }
                }
            }
        }

        Hint(
            "文件名里的时间戳是配对的唯一依据；候选按与视频时间的接近程度排序，默认选中最靠前的一条。",
            Modifier.padding(top = 8.dp)
        )
    }
}

@Composable
private fun PrepareCandidateRow(c: PrepareCandidate, picked: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(bottom = 10.dp).clip(RoundedCornerShape(M.Radius))
            .background(if (picked) M.AccentSoft else M.Surface)
            .border(1.dp, if (picked) M.Accent else M.Line, RoundedCornerShape(M.Radius))
            .clickable { onClick() }.padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(20.dp).clip(CircleShape)
                .background(if (picked) M.Accent else M.Surface2)
                .border(1.5.dp, if (picked) M.Accent else M.Line, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            if (picked) Box(Modifier.size(6.dp).clip(CircleShape).background(M.AccentInk))
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Mono(c.wav.fileName, size = 11.5f, weight = FontWeight.SemiBold)
            Spacer(Modifier.height(5.dp))
            Text(candidateSub(c), color = M.Muted, fontSize = 11.sp)
        }
        Spacer(Modifier.width(8.dp))
        Mono("${c.score}%", size = 13f, color = if (picked) M.Accent else M.Muted, weight = FontWeight.SemiBold)
    }
}

private fun candidateSub(c: PrepareCandidate): String {
    val ts = c.wav.timestampMs
    if (ts == null || c.gapMs == null) return "文件名里没有时间戳"
    val hms = SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(Date(ts))
    val gapSec = abs(c.gapMs) / 1000
    return when {
        c.gapMs > 0 -> "$hms · 比视频晚 $gapSec 秒"
        c.gapMs < 0 -> "$hms · 比视频早 $gapSec 秒"
        else -> "$hms · 与视频同时"
    }
}

private fun requiredAudioPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) arrayOf(Manifest.permission.READ_MEDIA_AUDIO)
    else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

private fun hasAudioPermission(ctx: Context): Boolean =
    requiredAudioPermissions().all {
        ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED
    }

private fun probeDuration(ctx: Context, uri: Uri): Long {
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(ctx, uri)
        r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
    } catch (e: Exception) {
        0L
    } finally {
        r.release()
    }
}
