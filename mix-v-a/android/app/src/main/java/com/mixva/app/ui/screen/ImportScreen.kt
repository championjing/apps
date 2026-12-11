package com.mixva.app.ui.screen

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.mixva.app.MixVaApp
import com.mixva.app.domain.match.TimestampParser
import com.mixva.app.domain.model.WavCandidate
import com.mixva.app.ui.design.*
import com.mixva.app.ui.model.displayName
import kotlinx.coroutines.launch

@Composable
fun ImportScreen(onBack: () -> Unit, onNext: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as MixVaApp
    val scope = rememberCoroutineScope()
    var videoUri by remember { mutableStateOf<String?>(null) }
    var videoName by remember { mutableStateOf("") }
    var wavs by remember { mutableStateOf<List<WavCandidate>>(emptyList()) }

    val commit: (List<WavCandidate>) -> Unit = { list ->
        val v = videoUri
        if (v != null) {
            val name = videoName
            scope.launch {
                val duration = probeDuration(ctx, Uri.parse(v))
                app.container.session.let { s ->
                    s.videoUri = v
                    s.videoName = name
                    s.videoDurationMs = duration
                    s.videoStampMs = app.container.timestampParser.parse(name)
                    s.wavs = list
                    s.chosen = null
                }
                onNext()
            }
        }
    }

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
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val granted = result.values.all { it }
        val scanned = if (granted) scanDeviceWavs(ctx, app.container.timestampParser) else emptyList()
        if (scanned.isNotEmpty()) wavs = scanned
        commit(scanned)
    }

    MixScreen(
        title = "选择视频", step = 1, onBack = onBack,
        bottom = {
            MixButton("扫描并匹配内录音轨", enabled = videoUri != null) {
                when {
                    wavs.isNotEmpty() -> commit(wavs)
                    hasAudioPermission(ctx) -> commit(scanDeviceWavs(ctx, app.container.timestampParser))
                    else -> permissionLauncher.launch(requiredAudioPermissions())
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
            kicker = "内录 WAV · 可选",
            value = if (wavs.isEmpty()) "不选则自动扫描本机" else "已选 ${wavs.size} 条内录",
            sub = if (wavs.isEmpty()) "也可以手动多选，按时间戳匹配" else wavs.joinToString("、") { it.fileName },
            ready = wavs.isNotEmpty(), emptyBadge = "自动扫描", readyBadge = "已选择",
            icon = MixIconKind.Wave,
            onClick = { wavPicker.launch(arrayOf("audio/*")) }
        )

        MixCard(padding = 14.dp) {
            Hint("VID_20261210_093045.mp4 这类名字里带拍摄时刻，匹配会把它当基准时间。未手动选择内录时，会扫描本机 WAV 并按文件名时间戳配对。")
        }
    }
}

private fun requiredAudioPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) arrayOf(Manifest.permission.READ_MEDIA_AUDIO)
    else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

private fun hasAudioPermission(ctx: Context): Boolean =
    requiredAudioPermissions().all {
        ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED
    }

private fun scanDeviceWavs(ctx: Context, parser: TimestampParser): List<WavCandidate> {
    val out = ArrayList<WavCandidate>()
    val projection = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME)
    runCatching {
        ctx.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, projection, null, null,
            "${MediaStore.Audio.Media.DATE_ADDED} DESC"
        )?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            while (c.moveToNext() && out.size < 500) {
                val name = c.getString(nameCol) ?: continue
                if (!name.endsWith(".wav", true)) continue
                val ts = parser.parse(name) ?: continue
                val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, c.getLong(idCol))
                out += WavCandidate(name, uri.toString(), ts)
            }
        }
    }
    return out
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
