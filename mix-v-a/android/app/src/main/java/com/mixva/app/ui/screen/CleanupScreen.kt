package com.mixva.app.ui.screen

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mixva.app.MixVaApp
import com.mixva.app.storage.EmitterPrefs
import com.mixva.app.ui.design.*
import com.mixva.app.ui.theme.M
import com.mixva.app.ui.vm.CleanupViewModel

@Composable
fun CleanupScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as MixVaApp
    val prefs = remember { EmitterPrefs(app) }
    val vm = viewModel { CleanupViewModel(app.container, prefs) }
    val s by vm.state.collectAsState()
    LaunchedEffect(Unit) { vm.refresh() }
    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        prefs.save(uri.toString()); vm.refresh()
    }

    MixScreen(
        title = "清理", onBack = onBack,
        bottom = {
            MixButton(if (s.running) "清理中…" else "执行清理", enabled = !s.running) { vm.askConfirm() }
        }
    ) {
        Eyebrow("本地空间")
        PageTitle("清理记录")
        Lede("删除已保存记录的本地副本和私有文件。相册成片保留，未完成的合成不会被清理。")

        Row(Modifier.padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TagChip("5 天", s.days == 5) { vm.setDays(5) }
            TagChip("10 天", s.days == 10) { vm.setDays(10) }
        }

        MixCard {
            SummaryRow("将删除", "${s.candidateCount} 条记录")
            SummaryRow("可回收", fmtMb(s.reclaimBytes))
            SummaryRow("未完成保留", "${s.unfinished} 条")
            s.message?.let { Hint(it, Modifier.padding(top = 10.dp), color = M.Accent) }
        }

        SectionLabel("发射器", Modifier.padding(bottom = 10.dp))
        MixCard {
            if (s.connected) {
                Text("已连接", color = M.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Hint(s.stats, Modifier.padding(top = 4.dp, bottom = 12.dp))
                s.wavs.forEach { w ->
                    Row(
                        Modifier.fillMaxWidth().clickable { vm.toggle(w.uri) }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(20.dp).clip(RoundedCornerShape(6.dp))
                                .background(if (w.uri in s.selected) M.Accent else M.Surface2)
                                .border(1.5.dp, if (w.uri in s.selected) M.Accent else M.Line, RoundedCornerShape(6.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            if (w.uri in s.selected) Box(Modifier.fillMaxSize().padding(4.dp).background(M.AccentInk, RoundedCornerShape(2.dp)))
                        }
                        Spacer(Modifier.width(10.dp))
                        Mono(w.name, size = 12f)
                    }
                }
            } else {
                Hint("连接发射器目录，可直接删除已完成的 WAV，给设备腾出空间。", Modifier.padding(bottom = 12.dp))
                MixButton("连接发射器", primary = false) { treePicker.launch(null) }
            }
        }
    }

    if (s.confirm) {
        AlertDialog(
            onDismissRequest = { vm.dismiss() },
            containerColor = M.Surface,
            title = { Text("确认清理", color = M.Ink) },
            text = { Text("将删除 ${s.candidateCount} 条已保存记录及私有副本，相册成片保留。", color = M.Muted) },
            confirmButton = {
                Box(
                    Modifier.clip(RoundedCornerShape(10.dp)).clickable { vm.confirm {} }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) { Text("确认", color = M.Accent, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = {
                Box(
                    Modifier.clip(RoundedCornerShape(10.dp)).clickable { vm.dismiss() }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) { Text("取消", color = M.Muted) }
            }
        )
    }
}

@Composable
private fun SummaryRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.Bottom) {
        Text(label, Modifier.weight(1f), color = M.Muted, fontSize = 12.sp)
        Mono(value, size = 12f, weight = FontWeight.SemiBold)
    }
}
