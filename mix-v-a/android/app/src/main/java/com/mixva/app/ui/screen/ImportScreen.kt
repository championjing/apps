package com.mixva.app.ui.screen

import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.mixva.app.MixVaApp
import com.mixva.app.domain.model.WavCandidate
import com.mixva.app.ui.design.*
import com.mixva.app.ui.model.displayName
import com.mixva.app.ui.theme.M
import kotlinx.coroutines.launch

@Composable
fun ImportScreen(onBack: () -> Unit, onNext: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as MixVaApp
    val scope = rememberCoroutineScope()
    var videoUri by remember { mutableStateOf<String?>(null) }
    var videoName by remember { mutableStateOf("") }
    var wavs by remember { mutableStateOf<List<WavCandidate>>(emptyList()) }

    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        videoUri = uri.toString()
        videoName = displayName(ctx, uri)
    }
    val wavPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        uris.forEach {
            ctx.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val picked = uris.map { u ->
            val name = displayName(ctx, u)
            WavCandidate(name, u.toString(), app.container.timestampParser.parse(name))
        }
        wavs = (wavs + picked).distinctBy { it.uri }
    }

    MixScreen(
        title = "选择视频", step = 1, onBack = onBack,
        bottom = {
            MixButton("扫描并匹配内录音轨", enabled = videoUri != null && wavs.isNotEmpty()) {
                val v = videoUri ?: return@MixButton
                val name = videoName
                scope.launch {
                    val duration = probeDuration(ctx, Uri.parse(v))
                    app.container.session.let { s ->
                        s.videoUri = v
                        s.videoName = name
                        s.videoDurationMs = duration
                        s.videoStampMs = app.container.timestampParser.parse(name)
                        s.wavs = wavs
                        s.chosen = null
                    }
                    onNext()
                }
            }
        }
    ) {
        Eyebrow("STEP 01")
        PageTitle("选择视频")
        Lede("在相册里点一条视频，内录音轨由文件名时间戳自动配对。")

        AssetCard(
            kicker = "原视频 · 小米拍摄",
            value = if (videoName.isBlank()) "从相册选择视频" else videoName,
            sub = if (videoUri == null) "MP4 / MOV，画面原样保留" else "画面原样保留，仅替换音轨",
            ready = videoUri != null, emptyBadge = "待选择", readyBadge = "已选择",
            onClick = { videoPicker.launch(arrayOf("video/*")) }
        )
        AssetCard(
            kicker = "内录 WAV",
            value = if (wavs.isEmpty()) "选择发射端内录文件" else "已选 ${wavs.size} 条内录",
            sub = if (wavs.isEmpty()) "可多选，按时间戳自动匹配" else wavs.joinToString("、") { it.fileName },
            ready = wavs.isNotEmpty(), emptyBadge = "待选择", readyBadge = "已选择",
            onClick = { wavPicker.launch(arrayOf("audio/*")) }
        )

        MixCard(padding = 14.dp) {
            Hint("VID_20261210_093045.mp4 这类名字里带拍摄时刻，匹配会把它当基准时间。内录 WAV 按文件名时间戳与视频自动配对。")
        }
    }
}

private fun probeDuration(ctx: android.content.Context, uri: Uri): Long {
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
