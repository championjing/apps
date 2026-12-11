package com.mixva.app.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.mixva.app.ui.design.*
import com.mixva.app.ui.theme.M
import com.mixva.app.ui.vm.MatchCandidate
import com.mixva.app.ui.vm.MatchViewModel
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

@Composable
fun MatchScreen(onBack: () -> Unit, onContinue: (Long) -> Unit) {
    val app = LocalContext.current.applicationContext as MixVaApp
    val vm = viewModel { MatchViewModel(app.container) }
    val state by vm.state.collectAsState()
    var progress by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        vm.scan()
        for (i in 0..100 step 5) { progress = i; delay(18) }
        progress = 100
    }
    val done = progress >= 100

    MixScreen(
        title = "自动匹配", step = 2, onBack = onBack,
        bottom = {
            MixButton("用这一条继续", enabled = done && state.selectedUri != null) {
                vm.proceed(onContinue)
            }
        }
    ) {
        Eyebrow("STEP 02")
        PageTitle("自动匹配")
        Lede("用视频文件名里的时间戳，在本机内录目录里找同一场录音。")

        Row(
            Modifier.fillMaxWidth().padding(bottom = 14.dp).clip(RoundedCornerShape(M.Radius))
                .background(M.Surface2).border(1.dp, M.Line, RoundedCornerShape(M.Radius))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MixIcon(MixIconKind.Clock, 21.dp, M.Accent)
            Spacer(Modifier.width(11.dp))
            Column {
                Text("基准时间 · 来自视频文件名", color = M.Muted, fontSize = 10.5.sp)
                Spacer(Modifier.height(3.dp))
                Mono(
                    state.baseMs?.let { fmtStamp(it) } ?: "文件名无可识别时间戳",
                    size = 13f, weight = FontWeight.SemiBold
                )
            }
        }

        if (!done) {
            StatusCard(
                text = "正在扫描本机内录目录", pct = progress,
                hint = "读取每条 WAV 文件名里的时间戳，按与基准时间的接近程度排序"
            )
        } else {
            if (state.candidates.isEmpty()) {
                MixCard(padding = 14.dp) { Hint("没有匹配到 WAV：可以返回上一步手动选择内录，或在视频页直接点扫描自动查找。") }
            }
            Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 10.dp), verticalAlignment = Alignment.Bottom) {
                SectionLabel("找到 ${state.candidates.size} 条候选", Modifier.weight(1f))
                Mono("按时间接近度排序", size = 10.5f, color = M.Muted)
            }
            state.candidates.forEach { c ->
                CandidateRow(c, c.wav.uri == state.selectedUri) { vm.choose(c.wav.uri) }
            }
            state.message?.let { Hint(it, Modifier.padding(top = 8.dp), color = M.Accent) }
            Hint("点任意一条可以改选。改选后，对齐页的偏移量和置信度会跟着变。", Modifier.padding(top = 4.dp))
        }
    }
}

@Composable
private fun CandidateRow(c: MatchCandidate, picked: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(bottom = 10.dp).clip(RoundedCornerShape(M.Radius))
            .background(if (picked) M.AccentSoft else M.Surface)
            .border(1.dp, if (picked) M.Accent else M.Line, RoundedCornerShape(M.Radius))
            .clickable { onClick() }.padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(20.dp).clip(CircleShape)
                .background(if (picked) M.Accent else M.Surface2)
                .border(1.5.dp, if (picked) M.Accent else M.Line, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            if (picked) Box(Modifier.size(6.dp).clip(CircleShape).background(M.AccentInk))
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Mono(c.wav.fileName, size = 11.5f, weight = FontWeight.SemiBold)
            Spacer(Modifier.height(5.dp))
            Text(candidateSub(c), color = M.Muted, fontSize = 11.sp)
        }
        Spacer(Modifier.width(8.dp))
        Mono("${c.score}%", size = 13f, color = if (picked) M.Accent else M.Muted, weight = FontWeight.SemiBold)
    }
}

private fun candidateSub(c: MatchCandidate): String {
    val ts = c.wav.timestampMs
    if (ts == null || c.gapMs == null) return "文件名里没有时间戳"
    val hms = SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(Date(ts))
    val gapSec = abs(c.gapMs) / 1000
    return when {
        c.gapMs > 0 -> "$hms · 比视频晚 $gapSec 秒"
        c.gapMs < 0 -> "$hms · 比视频早 $gapSec 秒"
        else -> "$hms · 与视频同时"
    }
}
