package com.mixva.app.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.mixva.app.ui.design.*
import com.mixva.app.worker.ExportWorker

@Composable
fun ProgressScreen(recordId: Long, onDone: (Long) -> Unit, onRetry: () -> Unit) {
    val ctx = LocalContext.current
    val infos by WorkManager.getInstance(ctx)
        .getWorkInfosForUniqueWorkFlow(ExportWorker.uniqueName(recordId))
        .collectAsState(initial = emptyList())
    val info = infos.firstOrNull()
    val succeeded = info?.state == WorkInfo.State.SUCCEEDED
    val failed = info?.state == WorkInfo.State.FAILED || info?.state == WorkInfo.State.CANCELLED
    val raw = info?.progress?.getInt(ExportWorker.KEY_PROGRESS, 0) ?: 0
    val pct = if (succeeded) 100 else raw

    LaunchedEffect(succeeded) { if (succeeded) onDone(recordId) }

    if (failed) {
        MixScreen(title = "导出失败", onBack = onRetry) {
            Spacer(Modifier.height(60.dp))
            Text("生成新视频时出错", color = com.mixva.app.ui.theme.M.Ink, fontSize = 18.sp)
            Spacer(Modifier.height(10.dp))
            Hint("可能是内录文件不可读或 FFmpeg 编码失败。返回导出设置重试，或换一条内录。")
            Spacer(Modifier.height(18.dp))
            MixButton("返回设置", primary = false, onClick = onRetry)
        }
    } else {
        RingProgress(
            pct = pct,
            stage = if (pct < 10) "正在复制视频流" else "正在写入内录音轨",
            hint = "画面保持原始编码，只写入对齐后的内录音轨"
        )
    }
}
