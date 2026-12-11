package com.mixva.app.ui.screen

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
import com.mixva.app.MixVaApp
import com.mixva.app.storage.EmitterPrefs
import com.mixva.app.ui.vm.CleanupViewModel

@OptIn(ExperimentalMaterial3Api::class)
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
        app.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        prefs.save(uri.toString()); vm.refresh()
    }
    Scaffold(topBar = { TopAppBar(title = { Text("清理") }, navigationIcon = { TextButton(onClick = onBack) { Text("返回") } }) }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = s.days == 5, onClick = { vm.setDays(5) }, label = { Text("5 天") })
                FilterChip(selected = s.days == 10, onClick = { vm.setDays(10) }, label = { Text("10 天") })
            }
            Text("将删除 ${s.candidateCount} 条记录，可回收 ${s.reclaimBytes / 1024 / 1024} MB；未完成 ${s.unfinished} 条保留")
            s.message?.let { Text(it) }
            if (s.connected) {
                Card { Column(Modifier.padding(12.dp)) { Text("发射器"); Text(s.stats) } }
                LazyColumn(Modifier.heightIn(max = 220.dp)) {
                    items(s.wavs, key = { it.uri }) { w ->
                        Row {
                            Checkbox(checked = w.uri in s.selected, onCheckedChange = { vm.toggle(w.uri) })
                            Text(w.name)
                        }
                    }
                }
            } else {
                TextButton(onClick = { treePicker.launch(null) }) { Text("连接发射器") }
            }
            Spacer(Modifier.weight(1f))
            Button(onClick = { vm.askConfirm() }, enabled = !s.running) { Text(if (s.running) "清理中…" else "执行清理") }
        }
    }
    if (s.confirm) {
        AlertDialog(
            onDismissRequest = { vm.dismiss() },
            title = { Text("确认清理") },
            text = { Text("将删除 ${s.candidateCount} 条已保存记录及私有副本，相册成片保留。") },
            confirmButton = { TextButton(onClick = { vm.confirm {} }) { Text("确认") } },
            dismissButton = { TextButton(onClick = { vm.dismiss() }) { Text("取消") } }
        )
    }
}
