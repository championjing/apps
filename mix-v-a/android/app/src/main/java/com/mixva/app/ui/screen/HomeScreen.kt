package com.mixva.app.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import com.mixva.app.MixVaApp
import com.mixva.app.data.db.entity.GainRecordEntity
import com.mixva.app.domain.gain.GainMath
import com.mixva.app.domain.gain.GainPreset
import com.mixva.app.ui.component.TagEditor
import com.mixva.app.ui.design.*
import com.mixva.app.ui.theme.M
import com.mixva.app.ui.util.openVideo
import com.mixva.app.ui.vm.HomeRecord
import com.mixva.app.ui.vm.HomeViewModel
import com.mixva.app.worker.ExportWorker

@Composable
fun HomeScreen(onImport: () -> Unit, onGain: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as MixVaApp
    val vm = viewModel {
        HomeViewModel(
            app.container.recordRepository,
            app.container.tagRepository,
            app.container.fileStore,
            app.container.gainRecordRepository
        )
    }
    val records by vm.records.collectAsState()
    val allTags by vm.allTags.collectAsState()
    val gainRecords by vm.gainRecords.collectAsState()
    var mode by rememberSaveable { mutableStateOf(HomeMode.Compose) }
    var recordsOpen by rememberSaveable { mutableStateOf(false) }
    var editId by remember { mutableStateOf<Long?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<Long>>(emptySet()) }

    MixScreen(
        title = "Mix音视频",
        bottom = {
            MixButton("开始处理") {
                if (mode == HomeMode.Compose) onImport() else onGain()
            }
        }
    ) {
        HomeModeTabs(mode, onSelect = { mode = it })
        ModeIntro(mode)

        if (mode == HomeMode.Audio) {
            GainRecordsSection(
                records = gainRecords,
                onOpen = { openVideo(ctx, it.albumUri) },
                onDelete = vm::deleteGainRecord,
                onClear = vm::clearGainRecords
            )
        }

        if (mode == HomeMode.Compose) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = if (recordsOpen) 10.dp else 4.dp)
                .clip(RoundedCornerShape(8.dp)).clickable { recordsOpen = !recordsOpen }.padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SectionLabel("合成记录", Modifier.weight(1f))
            Mono("${records.size} 条", size = 10.5f, color = M.Muted)
            Spacer(Modifier.width(6.dp))
            Box(Modifier.rotate(if (recordsOpen) 180f else 0f)) {
                MixIcon(MixIconKind.Chevron, 14.dp, M.Muted)
            }
        }

        if (recordsOpen) {
            if (records.isEmpty()) {
                Hint("还没有合成记录。", Modifier.padding(vertical = 6.dp))
            }
            records.forEach { r ->
                RecordItem(
                    record = r,
                    editing = editId == r.entity.id,
                    allTags = allTags,
                    onEdit = { editId = if (editId == r.entity.id) null else r.entity.id },
                    onToggleTag = { name, linked -> vm.toggleTag(r.entity.id, name, linked) },
                    onAddTag = { name -> vm.addTag(r.entity.id, name) },
                    onOpenVideo = {
                        val e = r.entity
                        val source = e.albumUri ?: e.localUri ?: e.videoUri
                        openVideo(ctx, source)
                    },
                    onRetry = {
                        vm.retry(r.entity.id) { id ->
                            WorkManager.getInstance(ctx).enqueueUniqueWork(
                                ExportWorker.uniqueName(id), ExistingWorkPolicy.KEEP, ExportWorker.request(id)
                            )
                        }
                    }
                )
            }
            if (records.isNotEmpty()) {
                TextLink("清除记录") {
                    selected = emptySet()
                    confirmClear = true
                }
            }
        }

        }
    }

    if (confirmClear) {
        ClearRecordsDialog(
            records = records,
            selected = selected,
            onToggle = { id -> selected = if (id in selected) selected - id else selected + id },
            onToggleAll = {
                selected = if (selected.size == records.size) emptySet() else records.map { it.entity.id }.toSet()
            },
            onDismiss = { confirmClear = false },
            onClearSelected = {
                val ids = selected
                confirmClear = false
                ids.forEach { WorkManager.getInstance(ctx).cancelUniqueWork(ExportWorker.uniqueName(it)) }
                if (ids.size == records.size) vm.clearRecords() else vm.deleteRecords(ids)
            },
            onClearAll = {
                confirmClear = false
                records.forEach {
                    WorkManager.getInstance(ctx).cancelUniqueWork(ExportWorker.uniqueName(it.entity.id))
                }
                vm.clearRecords()
            }
        )
    }
}

private enum class HomeMode { Compose, Audio }

@Composable
private fun HomeModeTabs(mode: HomeMode, onSelect: (HomeMode) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(bottom = 18.dp).clip(RoundedCornerShape(14.dp))
            .background(M.Surface2).border(1.dp, M.Line, RoundedCornerShape(14.dp)).padding(5.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        TabItem("合成视频", mode == HomeMode.Compose, Modifier.weight(1f)) { onSelect(HomeMode.Compose) }
        TabItem("音频调整", mode == HomeMode.Audio, Modifier.weight(1f)) { onSelect(HomeMode.Audio) }
    }
}

@Composable
private fun TabItem(text: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.height(52.dp).clip(RoundedCornerShape(10.dp))
            .background(if (selected) M.Accent else Color.Transparent)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            color = if (selected) M.AccentInk else M.Muted,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
        )
    }
}

@Composable
private fun ModeIntro(mode: HomeMode) {
    val title: String
    val desc: String
    when (mode) {
        HomeMode.Compose -> {
            title = "把内录音轨换进视频里"
            desc = "选一条视频，自动找到对应的内录音轨并替换原声，画面保持原样。"
        }
        HomeMode.Audio -> {
            title = "只调整视频原声音量"
            desc = "按口播或 Vlog 目标给出预期调整，试听后导出，画面不变。"
        }
    }
    Column(Modifier.fillMaxWidth().padding(bottom = 18.dp)) {
        Text(title, color = M.Ink, fontSize = 21.sp, fontWeight = FontWeight.SemiBold, lineHeight = 29.sp)
        Spacer(Modifier.height(7.dp))
        Text(desc, color = M.Muted, fontSize = 13.sp, lineHeight = 22.sp)
    }
}

@Composable
private fun GainRecordsSection(
    records: List<GainRecordEntity>,
    onOpen: (GainRecordEntity) -> Unit,
    onDelete: (Long) -> Unit,
    onClear: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().padding(bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SectionLabel("调整记录", Modifier.weight(1f))
        Mono("${records.size} 条", size = 10.5f, color = M.Muted)
    }
    if (records.isEmpty()) {
        Hint("还没有调整记录。", Modifier.padding(vertical = 6.dp))
        return
    }
    records.forEach { record ->
        val preset = runCatching { GainPreset.valueOf(record.preset) }.getOrNull()
        Row(
            Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(M.Radius))
                .background(M.Surface).border(1.dp, M.Line, RoundedCornerShape(M.Radius))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(38.dp).clip(RoundedCornerShape(9.dp)).background(M.Surface2)
                    .border(1.dp, M.Line, RoundedCornerShape(9.dp)),
                contentAlignment = Alignment.Center
            ) { MixIcon(MixIconKind.Wave, 18.dp, M.Accent) }
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    record.fileName, color = M.Ink, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    "${preset?.label ?: record.preset} · ${GainMath.gainText(record.gainDb)} · ${fmtDate(record.createdAt)}",
                    color = M.Muted, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                "打开", color = M.Accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { onOpen(record) }
                    .padding(horizontal = 4.dp, vertical = 4.dp)
            )
            Spacer(Modifier.width(4.dp))
            Text(
                "删除", color = M.Muted, fontSize = 11.5.sp,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { onDelete(record.id) }
                    .padding(horizontal = 4.dp, vertical = 4.dp)
            )
        }
    }
    TextLink("清除调整记录", onClear)
}

@Composable
private fun ClearRecordsDialog(
    records: List<HomeRecord>,
    selected: Set<Long>,
    onToggle: (Long) -> Unit,
    onToggleAll: () -> Unit,
    onDismiss: () -> Unit,
    onClearSelected: () -> Unit,
    onClearAll: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(M.Radius))
                .background(M.Surface).border(1.dp, M.Line, RoundedCornerShape(M.Radius))
                .padding(20.dp)
        ) {
            Text("清除合成记录", color = M.Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Hint("只删除本机记录和临时文件，相册里已保存的成片不受影响。")
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onToggleAll() }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CheckDot(selected.size == records.size)
                Spacer(Modifier.width(9.dp))
                Text("全选", Modifier.weight(1f), color = M.Ink, fontSize = 12.sp)
                Mono("${selected.size} / ${records.size}", size = 10.5f, color = M.Muted)
            }
            Column(Modifier.fillMaxWidth().heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                records.forEach { r ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                            .clickable { onToggle(r.entity.id) }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CheckDot(r.entity.id in selected)
                        Spacer(Modifier.width(9.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                r.entity.fileName, color = M.Ink, fontSize = 12.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                "${fmtDate(r.entity.createdAt)} · ${if (r.entity.saveState == "saved") "已保存到相册" else "待保存"}",
                                color = M.Muted, fontSize = 10.5.sp
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f)) { MixButton("取消", primary = false, onClick = onDismiss) }
                Box(Modifier.weight(1f)) {
                    MixButton("清除所选", enabled = selected.isNotEmpty(), onClick = onClearSelected)
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onClearAll() }
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.Center
            ) { Text("清除全部记录", color = M.Accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold) }
        }
    }
}

@Composable
private fun CheckDot(on: Boolean) {
    Box(
        Modifier.size(18.dp).clip(RoundedCornerShape(5.dp))
            .background(if (on) M.Accent else M.Surface2)
            .border(1.dp, if (on) M.Accent else M.Line, RoundedCornerShape(5.dp)),
        contentAlignment = Alignment.Center
    ) {
        if (on) MixIcon(MixIconKind.Check, 11.dp, Color.White)
    }
}

@Composable
private fun RecordItem(
    record: HomeRecord,
    editing: Boolean,
    allTags: List<String>,
    onEdit: () -> Unit,
    onToggleTag: (String, Boolean) -> Unit,
    onAddTag: (String) -> Unit,
    onOpenVideo: () -> Unit,
    onRetry: () -> Unit
) {
    val e = record.entity
    val saved = e.saveState == "saved"
    Column(
        Modifier.fillMaxWidth().padding(bottom = 10.dp).clip(RoundedCornerShape(M.Radius))
            .background(M.Surface).border(1.dp, M.Line, RoundedCornerShape(M.Radius))
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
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
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    "${fmtDuration(e.durationMs)} · 偏移 ${fmtOffsetShort(e.offsetMs)} · ${fmtDate(e.createdAt)}",
                    color = M.Muted, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                if (saved) "已保存到相册" else "待保存",
                color = if (saved) M.Accent else M.Muted, fontSize = 10.5.sp
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (record.tags.isEmpty()) {
                Text("还没有标签", color = M.Muted, fontSize = 11.sp)
            } else {
                record.tags.forEach { TagChip(it, true) {} }
            }
        }
        if (e.exportState == "failed") {
            Box(
                Modifier.fillMaxWidth().clickable { onRetry() }.padding(horizontal = 14.dp, vertical = 8.dp)
            ) { Text("导出失败 · 点此重试", color = M.Accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold) }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                if (e.albumUri != null) "打开成片" else "打开视频",
                color = M.Accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { onOpenVideo() }
                    .padding(horizontal = 2.dp, vertical = 3.dp)
            )
            Spacer(Modifier.width(14.dp))
            Text(
                if (editing) "收起标签" else "编辑标签",
                color = M.Muted, fontSize = 11.5.sp,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { onEdit() }
                    .padding(horizontal = 2.dp, vertical = 3.dp)
            )
        }
        if (editing) {
            Column(Modifier.fillMaxWidth().background(M.Surface2).padding(14.dp)) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(M.Line))
                Spacer(Modifier.height(13.dp))
                FieldLabel("编辑标签")
                TagEditor(
                    allTags = allTags,
                    selected = record.tags.toSet(),
                    onToggle = { t -> onToggleTag(t, t in record.tags) },
                    onAdd = onAddTag
                )
            }
        }
    }
}
