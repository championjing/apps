package com.mixva.app.ui.screen

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mixva.app.MixVaApp
import com.mixva.app.ui.vm.AlignViewModel
import kotlinx.coroutines.launch

enum class PreviewTrack { ORIGINAL, MIC, MIX }

data class AlignUiState(
    val offsetMs: Int = 0,
    val confidence: Double = 0.0,
    val needsRefine: Boolean = true,
    val track: PreviewTrack = PreviewTrack.MIX,
    val refWave: List<Float> = emptyList(),
    val micWave: List<Float> = emptyList(),
    val loading: Boolean = false,
    val message: String? = null
)

@Composable
fun AlignRoute(recordId: Long, onBack: () -> Unit, onExport: (Long) -> Unit) {
    val app = LocalContext.current.applicationContext as MixVaApp
    val vm = viewModel { AlignViewModel(app.container) }
    val state by vm.state.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(recordId) { vm.load(recordId) }
    AlignScreen(state,
        onOffset = vm::onOffset,
        onTrack = vm::onTrack,
        onAdopt = vm::onAdopt,
        onExport = {
            scope.launch {
                val record = app.container.recordRepository.recordById(recordId)
                if (record != null) {
                    app.container.recordRepository.updateOffset(recordId, state.offsetMs.toLong())
                }
                onExport(recordId)
            }
        },
        onBack = onBack)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlignScreen(
    state: AlignUiState,
    onOffset: (Int) -> Unit,
    onTrack: (PreviewTrack) -> Unit,
    onAdopt: () -> Unit,
    onExport: () -> Unit,
    onBack: () -> Unit
) {
    val refColor = MaterialTheme.colorScheme.primary
    val micColor = MaterialTheme.colorScheme.outline
    Scaffold(topBar = { TopAppBar(title = { Text("波形对齐") }, navigationIcon = { TextButton(onClick = onBack) { Text("返回") } }) }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Canvas(Modifier.fillMaxWidth().height(160.dp)) {
                drawWave(state.refWave, refColor, 0.25f)
                drawWave(state.micWave, micColor, 0.75f)
            }
            if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("偏移 ${state.offsetMs} ms · 置信度 ${"%.2f".format(state.confidence)}")
            state.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onOffset(state.offsetMs - 10) }) { Text("-10ms") }
                OutlinedButton(onClick = { onOffset(state.offsetMs + 10) }) { Text("+10ms") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PreviewTrack.entries.forEach { t ->
                    FilterChip(selected = state.track == t, onClick = { onTrack(t) }, label = { Text(t.name) })
                }
            }
            if (state.needsRefine) Text("置信度偏低，请试听或微调后点「采用当前偏移」")
            Spacer(Modifier.weight(1f))
            Button(onClick = onAdopt) { Text("采用当前偏移") }
            Button(onClick = onExport, enabled = !state.needsRefine) { Text("开始导出") }
        }
    }
}

private fun DrawScope.drawWave(wave: List<Float>, color: Color, centerRatio: Float) {
    if (wave.isEmpty()) return
    val mid = size.height * centerRatio
    val amp = size.height * 0.18f
    wave.forEachIndexed { i, v ->
        val x = size.width * i / wave.size.coerceAtLeast(1)
        drawLine(color, Offset(x, mid - v * amp), Offset(x, mid + v * amp))
    }
}
