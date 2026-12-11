package com.mixva.app.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.mixva.app.MixVaApp
import com.mixva.app.data.db.entity.RecordEntity
import com.mixva.app.worker.ExportWorker
import com.mixva.app.worker.SaveWorker
import kotlinx.coroutines.flow.map

@Composable
private fun rememberRecord(id: Long): RecordEntity? {
    val app = LocalContext.current.applicationContext as MixVaApp
    var record by remember(id) { mutableStateOf<RecordEntity?>(null) }
    LaunchedEffect(id) { record = app.container.recordRepository.recordById(id) }
    return record
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportScreen(recordId: Long, onBack: () -> Unit, onStarted: (Long) -> Unit) {
    val ctx = LocalContext.current
    val record = rememberRecord(recordId)
    Scaffold(topBar = { TopAppBar(title = { Text("导出设置") }, navigationIcon = { TextButton(onClick = onBack) { Text("返回") } }) }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("源视频：${record?.fileName ?: "-"}")
            Text("偏移：${record?.offsetMs ?: 0} ms（回对齐屏修改）")
            Text("输出：${record?.fileName?.removeSuffix(".mp4") ?: "video"}_mic_…ms.mp4")
            Text("音频：AAC 320k · 48kHz · 立体声")
            Spacer(Modifier.weight(1f))
            Button(onClick = {
                WorkManager.getInstance(ctx).enqueueUniqueWork(
                    ExportWorker.uniqueName(recordId),
                    ExistingWorkPolicy.REPLACE,
                    ExportWorker.request(recordId)
                )
                onStarted(recordId)
            }) { Text("开始导出") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProgressScreen(recordId: Long, onDone: (Long) -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val infos by WorkManager.getInstance(ctx)
        .getWorkInfosForUniqueWorkFlow(ExportWorker.uniqueName(recordId))
        .collectAsState(initial = emptyList())
    val info = infos.firstOrNull()
    val progress = info?.progress?.getInt(ExportWorker.KEY_PROGRESS, 0) ?: 0
    Scaffold(topBar = { TopAppBar(title = { Text("导出中") }, navigationIcon = { TextButton(onClick = onBack) { Text("返回") } }) }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            LinearProgressIndicator(progress = { if (info?.state == WorkInfo.State.SUCCEEDED) 1f else progress / 100f }, modifier = Modifier.fillMaxWidth())
            Text("${if (info?.state == WorkInfo.State.SUCCEEDED) 100 else progress}%")
            Text("状态：${info?.state?.name ?: "排队中"}")
            Spacer(Modifier.weight(1f))
            Button(onClick = { onDone(recordId) }, enabled = info?.state == WorkInfo.State.SUCCEEDED) { Text("查看结果") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DoneScreen(recordId: Long, onHome: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as MixVaApp
    val record = rememberRecord(recordId)
    var tags by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(record?.saveState == "saved") }
    LaunchedEffect(record?.saveState) { saved = record?.saveState == "saved" }
    Scaffold(topBar = { TopAppBar(title = { Text("完成") }) }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("输出：${record?.localUri ?: "已保存"}")
            OutlinedTextField(value = tags, onValueChange = { tags = it }, label = { Text("标签，用逗号分隔") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.weight(1f))
            Button(enabled = !saved, onClick = {
                saveTags(app, recordId, tags)
                WorkManager.getInstance(ctx).enqueueUniqueWork(
                    SaveWorker.uniqueName(record?.fileName ?: recordId.toString()),
                    ExistingWorkPolicy.KEEP,
                    SaveWorker.request(recordId)
                )
                saved = true
            }) { Text(if (saved) "已提交保存" else "保存到相册") }
            TextButton(onClick = onHome) { Text("返回首页") }
        }
    }
}

private fun saveTags(app: MixVaApp, recordId: Long, raw: String) {
    val names = raw.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }
    if (names.isEmpty()) return
    kotlinx.coroutines.runBlocking {
        val now = System.currentTimeMillis()
        names.forEach { name ->
            val tagId = app.container.tagRepository.getOrCreate(name, now)
            app.container.tagRepository.link(recordId, tagId)
        }
    }
}
