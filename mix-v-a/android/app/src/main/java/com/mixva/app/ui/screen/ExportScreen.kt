package com.mixva.app.ui.screen

import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import kotlinx.coroutines.launch
import com.mixva.app.MixVaApp
import com.mixva.app.data.db.entity.RecordEntity
import com.mixva.app.domain.export.ExportCommand
import com.mixva.app.ui.design.*
import com.mixva.app.ui.theme.M
import com.mixva.app.worker.ExportWorker
import kotlin.math.abs

@Composable
fun ExportScreen(recordId: Long, onBack: () -> Unit, onStarted: (Long) -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as MixVaApp
    val scope = rememberCoroutineScope()
    var record by remember { mutableStateOf<RecordEntity?>(null) }
    LaunchedEffect(recordId) { record = app.container.recordRepository.recordById(recordId) }

    val base = record?.fileName?.removeSuffix(".mp4")?.substringBeforeLast("_mic_") ?: "video"
    val offset = record?.offsetMs?.toInt() ?: 0
    var name by remember { mutableStateOf("") }
    LaunchedEffect(record?.id) { name = ExportCommand.fileName(base, offset) }

    val sourceSize by produceState<Long?>(null, record?.id) {
        val uri = record?.videoUri?.let(Uri::parse) ?: return@produceState
        value = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getLong(0) else null
        }
    }

    MixScreen(
        title = "导出设置", step = 4, onBack = onBack,
        bottom = {
            MixButton("生成新视频") {
                val output = name.ifBlank { null }
                WorkManager.getInstance(ctx).enqueueUniqueWork(
                    ExportWorker.uniqueName(recordId), ExistingWorkPolicy.REPLACE,
                    ExportWorker.request(recordId, output)
                )
                if (output != null) {
                    scope.launch { app.container.recordRepository.setFileName(recordId, output) }
                }
                onStarted(recordId)
            }
        }
    ) {
        Eyebrow("STEP 04")
        PageTitle("导出设置")
        Lede("原视频会保留，合成结果另存为一个新文件。")

        MixCard {
            FieldLabel("文件名")
            Box(
                Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(10.dp))
                    .background(M.Surface2).border(1.dp, M.Line, RoundedCornerShape(10.dp))
                    .padding(horizontal = 13.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                BasicTextField(
                    value = name, onValueChange = { name = it }, singleLine = true,
                    textStyle = TextStyle(color = M.Ink, fontSize = 13.sp, fontFamily = FontFamily.Monospace),
                    decorationBox = { inner ->
                        Box {
                            if (name.isEmpty()) Text("输出文件名", color = M.Muted, fontSize = 13.sp)
                            inner()
                        }
                    }
                )
            }
        }

        MixCard {
            FieldLabel("视频")
            OptRow(
                title = "直接复制视频流", sub = "画面不重新编码，画质和帧率不变，导出也更快",
                checked = true, radio = false
            )
        }

        MixCard {
            FieldLabel("内录音轨写入格式")
            OptRow(
                title = "AAC 320 kb/s", sub = "体积小，手机相册和社交平台都兼容",
                checked = true, radio = true
            )
        }

        MixCard {
            SummaryRow("输出时长", fmtDuration(record?.durationMs ?: 0))
            SummaryRow("预计大小", sourceSize?.let { "约 ${fmtMb(it)}" } ?: "按原片大小")
            SummaryRow("内录音轨", record?.sourceWav ?: "—")
            SummaryRow("裁掉的内录开头", fmtOffset(abs(offset).toLong()))
        }
    }
}

@Composable
private fun OptRow(title: String, sub: String, checked: Boolean, radio: Boolean) {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(20.dp).clip(if (radio) RoundedCornerShape(50) else RoundedCornerShape(6.dp))
                .background(if (checked) M.Accent else M.Surface2)
                .border(1.5.dp, if (checked) M.Accent else M.Line, if (radio) RoundedCornerShape(50) else RoundedCornerShape(6.dp)),
            contentAlignment = Alignment.Center
        ) {
            if (checked) {
                if (radio) Box(Modifier.size(7.dp).clip(RoundedCornerShape(50)).background(M.AccentInk))
                else Box(Modifier.fillMaxSize().padding(4.dp).background(M.AccentInk, RoundedCornerShape(2.dp)))
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = M.Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(3.dp))
            Text(sub, color = M.Muted, fontSize = 11.5.sp, lineHeight = 18.sp)
        }
    }
}

@Composable
private fun SummaryRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.Bottom) {
        Text(label, Modifier.weight(1f), color = M.Muted, fontSize = 12.sp)
        Mono(value, size = 12f, weight = FontWeight.SemiBold)
    }
}
