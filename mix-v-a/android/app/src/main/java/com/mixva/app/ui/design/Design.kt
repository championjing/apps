package com.mixva.app.ui.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mixva.app.ui.theme.M
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

enum class MixIconKind { Back, Chevron, Play, Pause, Restart, Wave, Video, Check, Clock, Share, Trash, Folder }

@Composable
fun MixScreen(
    title: String,
    step: Int? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    bottom: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        Modifier.fillMaxSize().background(M.Bg).statusBarsPadding()
    ) {
        MixTopBar(title, onBack, actions)
        if (step != null) StepBar(step)
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = M.ScreenPad).padding(top = 22.dp, bottom = 10.dp),
            content = content
        )
        if (bottom != null) {
            Column(Modifier.fillMaxWidth().background(M.Surface).navigationBarsPadding()) {
                HorizontalLine()
                Column(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 20.dp)
                ) { bottom() }
            }
        } else {
            Spacer(Modifier.navigationBarsPadding())
        }
    }
}

@Composable
private fun HorizontalLine() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(M.Line))
}

@Composable
fun MixTopBar(title: String, onBack: (() -> Unit)?, actions: @Composable RowScope.() -> Unit = {}) {
    Column(Modifier.fillMaxWidth().background(M.Bg)) {
        Row(
            Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onBack != null) {
                Box(
                    Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).clickable { onBack() },
                    contentAlignment = Alignment.Center
                ) { MixIcon(MixIconKind.Back, 20.dp, M.Ink) }
            }
            Text(
                title, Modifier.weight(1f).padding(start = if (onBack != null) 10.dp else 0.dp),
                color = M.Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold
            )
            Row(verticalAlignment = Alignment.CenterVertically, content = actions)
        }
        HorizontalLine()
    }
}

private val STEP_LABELS = listOf("视频", "对齐", "完成")

@Composable
fun StepBar(current: Int) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().height(46.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            STEP_LABELS.forEachIndexed { i, label ->
                val n = i + 1
                val on = n == current
                val done = n < current
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(20.dp).clip(CircleShape)
                            .background(if (on) M.Accent else if (done) M.AccentSoft else Color.Transparent)
                            .border(1.5.dp, if (on || done) M.Accent else M.Line, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "$n", color = if (on) M.AccentInk else if (done) M.Accent else M.Muted,
                            fontSize = 10.sp, fontWeight = FontWeight.Medium
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        label, color = if (on) M.Ink else M.Muted, fontSize = 9.5.sp,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
                if (i < STEP_LABELS.lastIndex) {
                    Box(
                        Modifier.padding(horizontal = 4.dp).width(12.dp).height(1.dp)
                            .background(if (n < current) M.Accent else M.Line)
                    )
                }
            }
        }
        HorizontalLine()
    }
}

@Composable
fun Eyebrow(text: String) {
    Text(
        text, Modifier.padding(bottom = 10.dp), color = M.Muted, fontSize = 10.5.sp,
        letterSpacing = 1.7.sp
    )
}

@Composable
fun PageTitle(text: String) {
    Text(
        text, Modifier.padding(bottom = 10.dp), color = M.Ink, fontSize = 25.sp,
        fontWeight = FontWeight.SemiBold, lineHeight = 33.sp, letterSpacing = (-0.3).sp
    )
}

@Composable
fun Lede(text: String) {
    Text(
        text, Modifier.padding(bottom = 22.dp), color = M.Muted, fontSize = 13.5.sp,
        lineHeight = 24.sp
    )
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, color = M.Ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier, color: Color = M.Muted) {
    Text(text, modifier, color = color, fontSize = 12.sp, lineHeight = 20.5.sp)
}

@Composable
fun FieldLabel(text: String) {
    Text(text, Modifier.padding(bottom = 7.dp), color = M.Muted, fontSize = 11.5.sp)
}

@Composable
fun Mono(text: String, modifier: Modifier = Modifier, size: Float = 12f, color: Color = M.Ink, weight: FontWeight = FontWeight.Normal, align: TextAlign? = null) {
    Text(
        text, modifier, color = color, fontSize = size.sp, fontFamily = FontFamily.Monospace,
        fontWeight = weight, textAlign = align
    )
}

@Composable
fun MixCard(modifier: Modifier = Modifier, padding: Dp = 16.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().padding(bottom = 12.dp).clip(RoundedCornerShape(M.Radius))
            .background(M.Surface).border(1.dp, M.Line, RoundedCornerShape(M.Radius))
            .padding(padding),
        content = content
    )
}

@Composable
fun MixButton(text: String, enabled: Boolean = true, primary: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val bg = if (primary && enabled) M.Accent else Color.Transparent
    val fg = when {
        primary && enabled -> M.AccentInk
        primary -> M.Muted
        else -> M.Ink
    }
    Box(
        modifier.fillMaxWidth().height(50.dp).clip(RoundedCornerShape(12.dp))
            .background(bg)
            .then(if (primary && !enabled) Modifier.background(M.Accent.copy(alpha = 0.38f)) else Modifier)
            .then(if (!primary) Modifier.border(1.dp, M.Line, RoundedCornerShape(12.dp)) else Modifier)
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun BarRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

@Composable
fun TextLink(text: String, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(44.dp).clickable { onClick() }, contentAlignment = Alignment.Center) {
        Text(text, color = M.Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun StatusCard(text: String, pct: Int, hint: String, busy: Boolean = true) {
    MixCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(8.dp).clip(CircleShape)
                    .background(if (busy) M.Accent.copy(alpha = 0.55f) else M.Accent)
            )
            Spacer(Modifier.width(9.dp))
            Text(text, Modifier.weight(1f), color = M.Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Mono("$pct%", size = 12f, color = M.Muted)
        }
        Spacer(Modifier.height(10.dp))
        ProgressTrack(pct)
        Hint(hint, Modifier.padding(top = 12.dp))
    }
}

@Composable
fun ProgressTrack(pct: Int, height: Dp = 4.dp) {
    Box(
        Modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(4.dp))
            .background(M.Surface2).border(1.dp, M.Line, RoundedCornerShape(4.dp))
    ) {
        Box(
            Modifier.fillMaxHeight().fillMaxWidth((pct / 100f).coerceIn(0f, 1f))
                .background(M.Accent)
        )
    }
}

@Composable
fun AssetCard(
    kicker: String, value: String, sub: String, ready: Boolean,
    emptyBadge: String, readyBadge: String,
    icon: MixIconKind = MixIconKind.Video, onClick: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().padding(bottom = 12.dp).clip(RoundedCornerShape(M.Radius))
            .background(if (ready) M.AccentSoft else M.Surface)
            .border(1.dp, if (ready) M.Accent else M.Line, RoundedCornerShape(M.Radius))
            .clickable { onClick() }.padding(15.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(46.dp).clip(RoundedCornerShape(11.dp))
                .background(if (ready) M.Surface else M.Surface2)
                .border(1.dp, if (ready) M.Accent else M.Line, RoundedCornerShape(11.dp)),
            contentAlignment = Alignment.Center
        ) { MixIcon(icon, 22.dp, if (ready) M.Accent else M.Muted) }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(kicker, color = M.Muted, fontSize = 11.5.sp)
            Spacer(Modifier.height(3.dp))
            Text(
                value, color = M.Ink, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold,
                lineHeight = 19.sp
            )
            Spacer(Modifier.height(4.dp))
            Text(sub, color = M.Muted, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace)
        }
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier.clip(RoundedCornerShape(6.dp))
                .background(if (ready) M.Accent else M.Surface2)
                .border(1.dp, if (ready) M.Accent else M.Line, RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(
                if (ready) readyBadge else emptyBadge,
                color = if (ready) M.AccentInk else M.Muted, fontSize = 10.5.sp
            )
        }
    }
}

@Composable
fun TagChip(text: String, on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 26.dp).clip(RoundedCornerShape(999.dp))
            .background(if (on) M.AccentSoft else M.Surface2)
            .border(1.dp, if (on) M.Accent else M.Line, RoundedCornerShape(999.dp))
            .clickable { onClick() }.padding(horizontal = 9.dp, vertical = 4.dp)
    ) {
        Text(text, color = if (on) M.Accent else M.Muted, fontSize = 10.5.sp)
    }
}

@Composable
fun WaveBlock(name: String, fmt: String, wave: List<Float>, color: Color) {
    Column(Modifier.padding(bottom = 14.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.Bottom) {
            Text(name, Modifier.weight(1f), color = M.Ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Mono(fmt, size = 10.5f, color = M.Muted)
        }
        Box(
            Modifier.fillMaxWidth().height(78.dp).clip(RoundedCornerShape(M.RadiusMini))
                .background(M.Surface2).border(1.dp, M.Line, RoundedCornerShape(M.RadiusMini))
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val mid = size.height / 2
                drawLine(M.Line, Offset(0f, mid), Offset(size.width, mid), 1f)
                if (wave.isEmpty()) return@Canvas
                val step = 2.5.dp.toPx()
                val ampMax = mid - 6.dp.toPx()
                var x = 0f
                while (x < size.width) {
                    val idx = ((x / size.width) * wave.size).toInt().coerceIn(0, wave.lastIndex)
                    val a = wave[idx].coerceIn(0f, 1f) * ampMax
                    if (a > 0.5f) drawLine(color.copy(alpha = 0.92f), Offset(x, mid - a), Offset(x, mid + a), 1.7.dp.toPx(), StrokeCap.Round)
                    x += step
                }
            }
        }
    }
}

@Composable
fun RingProgress(pct: Int, stage: String, hint: String) {
    Column(
        Modifier.fillMaxSize().background(M.Bg).statusBarsPadding().padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(Modifier.size(120.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val stroke = 6.dp.toPx()
                val inset = stroke / 2
                drawArc(
                    M.Line, 0f, 360f, false,
                    topLeft = Offset(inset, inset),
                    size = Size(size.width - stroke, size.height - stroke),
                    style = Stroke(stroke)
                )
                drawArc(
                    M.Accent, -90f, 360f * (pct / 100f).coerceIn(0f, 1f), false,
                    topLeft = Offset(inset, inset),
                    size = Size(size.width - stroke, size.height - stroke),
                    style = Stroke(stroke, cap = StrokeCap.Round)
                )
            }
            Mono("$pct%", size = 22f, color = M.Accent, weight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(22.dp))
        Text(stage, color = M.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Hint(hint, color = M.Muted)
    }
}

@Composable
fun MixIcon(kind: MixIconKind, size: Dp, tint: Color) {
    Canvas(Modifier.size(size)) {
        val s = this.size.minDimension / 24f
        fun p(x: Float, y: Float) = Offset(x * s, y * s)
        val w = 2f * s
        when (kind) {
            MixIconKind.Back -> {
                val path = Path().apply { moveTo(15 * s, 5 * s); lineTo(8 * s, 12 * s); lineTo(15 * s, 19 * s) }
                drawPath(path, tint, style = Stroke(w, cap = StrokeCap.Round))
            }
            MixIconKind.Chevron -> {
                val path = Path().apply { moveTo(6 * s, 9 * s); lineTo(12 * s, 15 * s); lineTo(18 * s, 9 * s) }
                drawPath(path, tint, style = Stroke(w * 0.7f, cap = StrokeCap.Round))
            }
            MixIconKind.Play -> {
                val path = Path().apply { moveTo(8 * s, 5 * s); lineTo(19 * s, 12 * s); lineTo(8 * s, 19 * s); close() }
                drawPath(path, tint)
            }
            MixIconKind.Pause -> {
                drawRect(tint, p(7f, 5f), Size(3.2f * s, 14 * s))
                drawRect(tint, p(13.8f, 5f), Size(3.2f * s, 14 * s))
            }
            MixIconKind.Restart -> {
                drawRect(tint, p(5f, 5f), Size(2.4f * s, 14 * s))
                val path = Path().apply {
                    moveTo(19 * s, 5 * s); lineTo(19 * s, 19 * s); lineTo(8.5f * s, 12 * s); close()
                }
                drawPath(path, tint)
            }
            MixIconKind.Wave -> {
                val hs = listOf(4f, 9f, 16f, 7f, 13f, 6f, 1f)
                hs.forEachIndexed { i, h ->
                    val x = (2f + i * 3.4f) * s
                    drawLine(tint, p(x, 13f - h / 2), p(x, 13f + h / 2), w * 0.85f, StrokeCap.Round)
                }
            }
            MixIconKind.Video -> {
                drawRoundRect(tint, p(2f, 5f), Size(14 * s, 14 * s), CornerRadius(2.5f * s), style = Stroke(w * 0.75f))
                val path = Path().apply { moveTo(16.5f * s, 9.5f * s); lineTo(21 * s, 7 * s); lineTo(21 * s, 17 * s); lineTo(16.5f * s, 14.5f * s); close() }
                drawPath(path, tint, style = Stroke(w * 0.75f))
            }
            MixIconKind.Folder -> {
                val path = Path().apply {
                    moveTo(3 * s, 6.5f * s); lineTo(9 * s, 6.5f * s); lineTo(11 * s, 9 * s)
                    lineTo(21 * s, 9 * s); lineTo(21 * s, 18.5f * s); lineTo(3 * s, 18.5f * s); close()
                }
                drawPath(path, tint, style = Stroke(w * 0.75f))
            }
            MixIconKind.Check -> {
                val path = Path().apply { moveTo(5 * s, 13f * s); lineTo(10 * s, 18 * s); lineTo(20 * s, 7 * s) }
                drawPath(path, tint, style = Stroke(w, cap = StrokeCap.Round))
            }
            MixIconKind.Clock -> {
                drawCircle(tint, 7.5f * s, p(12f, 12f), style = Stroke(w * 0.75f))
                drawLine(tint, p(12f, 7.5f), p(12f, 12f), w * 0.7f, StrokeCap.Round)
                drawLine(tint, p(12f, 12f), p(15f, 13.8f), w * 0.7f, StrokeCap.Round)
            }
            MixIconKind.Share -> {
                drawLine(tint, p(12f, 15f), p(12f, 3.5f), w * 0.8f, StrokeCap.Round)
                val path = Path().apply { moveTo(8 * s, 7 * s); lineTo(12 * s, 3 * s); lineTo(16 * s, 7 * s) }
                drawPath(path, tint, style = Stroke(w * 0.8f, cap = StrokeCap.Round))
                drawRoundRect(tint, p(5f, 11f), Size(14 * s, 10 * s), CornerRadius(2f * s), style = Stroke(w * 0.75f))
            }
            MixIconKind.Trash -> {
                drawLine(tint, p(4f, 6.5f), p(20f, 6.5f), w * 0.8f, StrokeCap.Round)
                drawRoundRect(tint, p(6f, 6.5f), Size(12 * s, 14 * s), CornerRadius(2f * s), style = Stroke(w * 0.75f))
                drawLine(tint, p(10f, 4f), p(14f, 4f), w * 0.8f, StrokeCap.Round)
            }
        }
    }
}

@Composable
fun rememberToast(): ToastState {
    val ctx = LocalContext.current
    return androidx.compose.runtime.remember { ToastState(ctx) }
}

class ToastState(private val ctx: android.content.Context) {
    fun show(msg: String) {
        android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()
    }
}

fun fmtDuration(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%02d:%02d", m, s)
}

fun fmtDate(ms: Long): String {
    val now = System.currentTimeMillis()
    val df = if (now - ms < 86_400_000L * 2) SimpleDateFormat("昨天 HH:mm", Locale.CHINA)
    else SimpleDateFormat("M 月 d 日 HH:mm", Locale.CHINA)
    return df.format(Date(ms))
}

fun fmtStamp(ms: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date(ms))

fun fmtOffset(ms: Long): String {
    val sign = if (ms < 0) "-" else "+"
    val absMs = abs(ms)
    val sec = absMs / 1000
    val frac = absMs % 1000
    return "$sign$sec.${frac.toString().padStart(3, '0')} s"
}

fun fmtOffsetShort(ms: Long): String {
    if (ms == 0L) return "0 ms"
    return "${if (ms > 0) "+" else "-"}${abs(ms) / 1000.0}".let {
        if (abs(ms) % 1000 == 0L) "${if (ms > 0) "+" else "-"}${abs(ms) / 1000} s" else String.format(Locale.US, "%+.3f s", ms / 1000.0)
    }
}

fun fmtMb(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f GB", bytes / 1024.0 / 1024 / 1024)
    bytes >= 1024L * 1024 -> String.format(Locale.US, "%.0f MB", bytes / 1024.0 / 1024)
    else -> String.format(Locale.US, "%d KB", (bytes / 1024).coerceAtLeast(1))
}

fun pct(v: Double): Int = (v * 100).roundToInt().coerceIn(0, 100)
