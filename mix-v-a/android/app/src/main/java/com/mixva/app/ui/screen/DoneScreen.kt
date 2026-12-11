package com.mixva.app.ui.screen

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import com.mixva.app.MixVaApp
import com.mixva.app.data.db.entity.RecordEntity
import com.mixva.app.ui.design.*
import com.mixva.app.ui.theme.M
import com.mixva.app.worker.SaveWorker
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
@OptIn(ExperimentalLayoutApi::class)
fun DoneScreen(recordId: Long, onHome: () -> Unit, onAgain: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as MixVaApp
    val scope = rememberCoroutineScope()
    var record by remember { mutableStateOf<RecordEntity?>(null) }
    var saveRequested by remember { mutableStateOf(false) }
    val tagsFlow = remember { app.container.tagRepository.observeAll() }
    val linksFlow = remember { app.container.tagRepository.observeLinks() }
    val allTags by tagsFlow.collectAsState(initial = emptyList())
    val links by linksFlow.collectAsState(initial = emptyList())
    val selected = links.filter { it.recordId == recordId }.map { it.name }.toSet()

    LaunchedEffect(recordId) { record = app.container.recordRepository.recordById(recordId) }
    LaunchedEffect(saveRequested) {
        var i = 0
        while (saveRequested && i < 60) {
            record = app.container.recordRepository.recordById(recordId)
            if (record?.saveState == "saved") break
            delay(1000); i++
        }
    }

    val saved = record?.saveState == "saved"
    val currentSize = record?.localUri?.let { runCatching { File(it).length() }.getOrNull() } ?: 0L
    var knownSize by remember(recordId) { mutableStateOf(0L) }
    LaunchedEffect(currentSize) { if (currentSize > 0) knownSize = currentSize }
    val fileName = record?.localUri?.substringAfterLast('/') ?: record?.fileName ?: ""

    MixScreen(
        title = "完成", step = 5, onBack = onHome,
        bottom = {
            BarRow {
                MixButton(
                    if (saved) "已保存到相册" else if (saveRequested) "保存中…" else "保存到相册",
                    enabled = !saved && !saveRequested,
                    modifier = Modifier.weight(1f)
                ) {
                    WorkManager.getInstance(ctx).enqueueUniqueWork(
                        SaveWorker.uniqueName(record?.fileName ?: recordId.toString()),
                        ExistingWorkPolicy.KEEP,
                        SaveWorker.request(recordId)
                    )
                    saveRequested = true
                }
                MixButton("分享", primary = false, modifier = Modifier.weight(1f)) {
                    share(ctx, record)
                }
            }
        }
    ) {
        MixCard(padding = 18.dp) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier.size(54.dp).clip(CircleShape).background(M.AccentSoft),
                    contentAlignment = Alignment.Center
                ) { MixIcon(MixIconKind.Check, 26.dp, M.Accent) }
                Spacer(Modifier.height(16.dp))
                Text("新视频已生成", color = M.Ink, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text(
                    "声音来自发射端内录，画面还是原来那一帧没动。",
                    color = M.Muted, fontSize = 12.5.sp, textAlign = TextAlign.Center, lineHeight = 22.sp
                )
                Spacer(Modifier.height(18.dp))
                FramePreview(record?.durationMs ?: 0)
                Spacer(Modifier.height(14.dp))
                Text(
                    fileName, Modifier.fillMaxWidth(), color = M.Ink, fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                )
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                    Hint("H.265 视频 + 内录音轨", Modifier.weight(1f))
                    Mono(if (knownSize > 0) fmtMb(knownSize) else "—", size = 11.5f, color = M.Muted)
                }
                Spacer(Modifier.height(10.dp))
                Mono(record?.sourceWav ?: "—", size = 11f, color = M.Muted)
            }
        }

        MixCard {
            FieldLabel("给这条视频加标签")
            FlowRow(
                Modifier.fillMaxWidth().padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (allTags.isEmpty()) Text("还没有标签，先建一个", color = M.Muted, fontSize = 11.sp)
                allTags.forEach { t ->
                    TagChip(t, t in selected) {
                        scope.launch {
                            val tagId = app.container.tagRepository.getOrCreate(t, System.currentTimeMillis())
                            if (t in selected) app.container.tagRepository.unlink(recordId, tagId)
                            else app.container.tagRepository.link(recordId, tagId)
                        }
                    }
                }
            }
            DoneTagAdd { name ->
                scope.launch {
                    val tagId = app.container.tagRepository.getOrCreate(name.trim(), System.currentTimeMillis())
                    app.container.tagRepository.link(recordId, tagId)
                }
            }
            Hint("已有标签可以直接点选，也可以现场新建一个。", Modifier.padding(top = 12.dp))
        }

        if (saved) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 12.dp).clip(RoundedCornerShape(M.Radius))
                    .background(M.AccentSoft).border(1.dp, M.Accent, RoundedCornerShape(M.Radius))
                    .padding(horizontal = 13.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MixIcon(MixIconKind.Check, 17.dp, M.Accent)
                Spacer(Modifier.width(9.dp))
                Text("本地副本已清理，相册里只保留这一份", color = M.Ink, fontSize = 12.sp)
            }
        }

        TextLink("再合成一条", onAgain)
    }
}

@Composable
private fun FramePreview(durationMs: Long) {
    Box(
        Modifier.fillMaxWidth().height(172.dp).clip(RoundedCornerShape(M.Radius))
            .background(Color(0xFFD8DCD6)).border(1.dp, M.Line, RoundedCornerShape(M.Radius))
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width; val h = size.height
            drawRect(Color(0xFFC7CFCA), size = Size(w, h * 0.5f))
            drawCircle(Color(0xFFEBE6D8), radius = w * 0.062f, center = Offset(w * 0.79f, h * 0.23f))
            val far = Path().apply {
                moveTo(0f, h * 0.56f); lineTo(w * 0.2f, h * 0.38f); lineTo(w * 0.37f, h * 0.56f)
                lineTo(w * 0.55f, h * 0.34f); lineTo(w * 0.74f, h * 0.57f); lineTo(w, h * 0.42f)
                lineTo(w, h); lineTo(0f, h); close()
            }
            drawPath(far, Color(0xFF9AA9A0))
            val near = Path().apply {
                moveTo(0f, h * 0.72f); lineTo(w * 0.27f, h * 0.60f); lineTo(w * 0.47f, h * 0.73f)
                lineTo(w * 0.71f, h * 0.58f); lineTo(w, h * 0.74f); lineTo(w, h); lineTo(0f, h); close()
            }
            drawPath(near, Color(0xFF7D8F86))
            drawRect(Color(0xFF5E6F67), topLeft = Offset(0f, h * 0.87f), size = Size(w, h * 0.13f))
            val grass = Color(0xFF2C3B36).copy(alpha = 0.55f)
            var x = w * 0.37f
            while (x < w * 0.72f) {
                drawLine(grass, Offset(x, h * 0.71f), Offset(x, h * 0.62f), 1.6.dp.toPx())
                x += w * 0.045f
            }
        }
        Box(
            Modifier.align(Alignment.BottomEnd).padding(10.dp).clip(RoundedCornerShape(5.dp))
                .background(Color.Black.copy(alpha = 0.62f)).padding(horizontal = 7.dp, vertical = 4.dp)
        ) {
            Text(fmtDuration(durationMs), color = Color.White, fontSize = 10.5.sp)
        }
    }
}

@Composable
private fun DoneTagAdd(onAdd: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(10.dp)).background(M.Surface)
                .border(1.dp, M.Line, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            BasicTextField(
                value = text, onValueChange = { text = it }, singleLine = true,
                textStyle = TextStyle(color = M.Ink, fontSize = 13.sp),
                decorationBox = { inner ->
                    Box {
                        if (text.isEmpty()) Text("新标签名称", color = M.Muted, fontSize = 13.sp)
                        inner()
                    }
                }
            )
        }
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier.height(44.dp).clip(RoundedCornerShape(10.dp)).background(M.Accent)
                .clickable { if (text.isNotBlank()) { onAdd(text); text = "" } }
                .padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center
        ) { Text("添加", color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold) }
    }
}

private fun share(ctx: android.content.Context, record: RecordEntity?) {
    record ?: return
    val uri = record.albumUri ?: record.localUri ?: return
    runCatching {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, Uri.parse(uri))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(Intent.createChooser(intent, "分享新视频"))
    }
}
