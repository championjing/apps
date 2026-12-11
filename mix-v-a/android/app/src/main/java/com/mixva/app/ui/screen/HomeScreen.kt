package com.mixva.app.ui.screen

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import com.mixva.app.MixVaApp
import com.mixva.app.data.db.entity.RecordEntity
import com.mixva.app.ui.vm.HomeViewModel
import com.mixva.app.worker.ExportWorker

private fun displayName(ctx: android.content.Context, uri: Uri): String =
    ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    } ?: (uri.lastPathSegment ?: "video.mp4")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onCleanup: () -> Unit, onStartAlign: (Long) -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as MixVaApp
    val model = viewModel { HomeViewModel(app.container.recordRepository) }
    val records by model.records.collectAsState(initial = emptyList())
    var videoUri by remember { mutableStateOf<String?>(null) }
    var videoName by remember { mutableStateOf("") }
    var micUri by remember { mutableStateOf<String?>(null) }
    var micName by remember { mutableStateOf("") }

    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        videoUri = uri.toString(); videoName = displayName(ctx, uri)
    }
    val micPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        micUri = uri.toString(); micName = displayName(ctx, uri)
    }

    Scaffold(topBar = {
        TopAppBar(title = { Text("MixVA") }, actions = { TextButton(onClick = onCleanup) { Text("清理") } })
    }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Card {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("1 选视频 · 2 选内录 · 3 对齐", style = MaterialTheme.typography.titleSmall)
                    OutlinedButton(onClick = { videoPicker.launch(arrayOf("video/*")) }) {
                        Text(if (videoUri == null) "选择视频" else "视频：$videoName")
                    }
                    OutlinedButton(onClick = { micPicker.launch(arrayOf("audio/*")) }) {
                        Text(if (micUri == null) "选择内录 WAV" else "内录：$micName")
                    }
                    Button(
                        enabled = videoUri != null && micUri != null,
                        onClick = {
                            model.startAlign(videoName, videoUri!!, micUri, 0L) { id -> onStartAlign(id) }
                        }
                    ) { Text("开始对齐") }
                }
            }
            Text("记录", style = MaterialTheme.typography.titleSmall)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(records, key = { it.id }) { r ->
                    RecordRow(r, onRetry = {
                        model.retry(r.id) { id ->
                            WorkManager.getInstance(ctx).enqueueUniqueWork(
                                ExportWorker.uniqueName(id),
                                ExistingWorkPolicy.KEEP,
                                ExportWorker.request(id)
                            )
                        }
                    })
                }
            }
        }
    }
}

@Composable
private fun RecordRow(r: RecordEntity, onRetry: () -> Unit) {
    Card {
        Column(Modifier.padding(12.dp)) {
            Text(r.fileName, style = MaterialTheme.typography.titleSmall)
            Text("导出 ${r.exportState} ${r.exportProgress}% · 保存 ${r.saveState}")
            if (r.exportState == "failed") TextButton(onClick = onRetry) { Text("重试") }
            if (r.emitterDeletedAt != null) Text("源 WAV 已从发射器删除", style = MaterialTheme.typography.bodyMedium)
            if (r.localUri == null && r.saveState != "saved") Text("原文件已清理，可重新对齐导出")
        }
    }
}
