package com.mixva.app.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import com.mixva.app.MixVaApp
import com.mixva.app.ui.design.*
import com.mixva.app.ui.theme.M
import com.mixva.app.ui.vm.HomeRecord
import com.mixva.app.ui.vm.HomeViewModel
import com.mixva.app.worker.ExportWorker

@Composable
fun HomeScreen(onCleanup: () -> Unit, onImport: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as MixVaApp
    val vm = viewModel { HomeViewModel(app.container.recordRepository, app.container.tagRepository) }
    val records by vm.records.collectAsState()
    val allTags by vm.allTags.collectAsState()
    var openId by remember { mutableStateOf<Long?>(null) }

    MixScreen(
        title = "内录音轨合成",
        actions = {
            Box(Modifier.clip(RoundedCornerShape(10.dp)).clickable { onCleanup() }.padding(horizontal = 10.dp, vertical = 8.dp)) {
                Text("清理", color = M.Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        },
        bottom = { MixButton("开始合成", onClick = onImport) }
    ) {
        HeroMark()
        Eyebrow("DJI MIC MINI 2S · 内录")
        PageTitle("把内录音轨\n换进视频里")
        Lede("发射端内录的声音更干净。对齐两条音轨的时间差之后，用内录替换手机视频的原声，画面编码保持原样。")

        Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.Bottom) {
            SectionLabel("合成记录", Modifier.weight(1f))
            Mono("${records.size} 条", size = 10.5f, color = M.Muted)
        }

        records.forEach { r ->
            RecordItem(
                record = r,
                open = openId == r.entity.id,
                allTags = allTags,
                onToggleOpen = { openId = if (openId == r.entity.id) null else r.entity.id },
                onToggleTag = { name, linked -> vm.toggleTag(r.entity.id, name, linked) },
                onAddTag = { name -> vm.addTag(r.entity.id, name) },
                onRetry = {
                    vm.retry(r.entity.id) { id ->
                        WorkManager.getInstance(ctx).enqueueUniqueWork(
                            ExportWorker.uniqueName(id), ExistingWorkPolicy.KEEP, ExportWorker.request(id)
                        )
                    }
                }
            )
        }

        Box(
            Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(M.Radius))
                .border(1.dp, M.Line, RoundedCornerShape(M.Radius)).padding(12.dp)
        ) {
            Hint("文件名带录制时间戳，选一条视频就能自动找到对应那段。合成结果记在本地，保存到相册后本机不留副本。")
        }
    }
}

@Composable
private fun HeroMark() {
    Box(
        Modifier.padding(bottom = 20.dp).size(52.dp).clip(RoundedCornerShape(15.dp))
            .background(M.AccentSoft),
        contentAlignment = Alignment.Center
    ) { MixIcon(MixIconKind.Wave, 26.dp, M.Accent) }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun RecordItem(
    record: HomeRecord,
    open: Boolean,
    allTags: List<String>,
    onToggleOpen: () -> Unit,
    onToggleTag: (String, Boolean) -> Unit,
    onAddTag: (String) -> Unit,
    onRetry: () -> Unit
) {
    val e = record.entity
    Column(
        Modifier.fillMaxWidth().padding(bottom = 10.dp).clip(RoundedCornerShape(M.Radius))
            .background(M.Surface).border(1.dp, M.Line, RoundedCornerShape(M.Radius))
    ) {
        Row(
            Modifier.fillMaxWidth().clickable { onToggleOpen() }.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(9.dp)).background(M.Surface2)
                    .border(1.dp, M.Line, RoundedCornerShape(9.dp)),
                contentAlignment = Alignment.Center
            ) { MixIcon(MixIconKind.Video, 18.dp, M.Muted) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    e.fileName, color = M.Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    "${fmtDuration(e.durationMs)} · 偏移 ${fmtOffsetShort(e.offsetMs)} · ${fmtDate(e.createdAt)}",
                    color = M.Muted, fontSize = 11.5.sp, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            MixIcon(MixIconKind.Chevron, 14.dp, M.Muted)
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (record.tags.isEmpty()) {
                Text("还没有标签", color = M.Muted, fontSize = 11.sp)
            } else {
                record.tags.forEach { TagChip(it, true) {} }
            }
            Spacer(Modifier.weight(1f))
            val saved = e.saveState == "saved"
            Text(
                if (saved) "已保存到相册" else "待保存",
                color = if (saved) M.Accent else M.Muted, fontSize = 10.5.sp
            )
        }
        if (e.exportState == "failed") {
            Box(
                Modifier.fillMaxWidth().clickable { onRetry() }.padding(horizontal = 14.dp, vertical = 10.dp)
            ) { Text("导出失败 · 点此重试", color = M.Accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold) }
        }
        if (open) {
            Column(Modifier.fillMaxWidth().background(M.Surface2).padding(14.dp)) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(M.Line))
                Spacer(Modifier.height(13.dp))
                FieldLabel("编辑标签")
                FlowRow(
                    Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (allTags.isEmpty()) Text("还没有标签，先建一个", color = M.Muted, fontSize = 11.sp)
                    allTags.forEach { t -> TagChip(t, t in record.tags) { onToggleTag(t, t in record.tags) } }
                }
                TagAddRow(onAddTag)
            }
        }
    }
}

@Composable
private fun TagAddRow(onAdd: (String) -> Unit) {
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
                .clickable {
                    if (text.isNotBlank()) { onAdd(text); text = "" }
                }.padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center
        ) { Text("添加", color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold) }
    }
}
