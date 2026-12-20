package com.mixva.app.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mixva.app.domain.gain.GainBasis
import com.mixva.app.domain.gain.GainMath
import com.mixva.app.domain.gain.GainPreset
import com.mixva.app.domain.gain.LoudnessReport
import com.mixva.app.ui.design.*
import com.mixva.app.ui.theme.M
import com.mixva.app.ui.vm.GainPreviewUi

@Composable
@OptIn(ExperimentalLayoutApi::class)
fun GainPanel(
    report: LoudnessReport?,
    gainDb: Double,
    preset: GainPreset,
    analyzing: Boolean,
    step: Int,
    total: Int,
    preview: GainPreviewUi,
    onPreset: (GainPreset) -> Unit,
    onGain: (Double) -> Unit,
    onReset: () -> Unit,
    onPreview: () -> Unit
) {
    val advice = report?.let { GainMath.advise(it.lufs, it.truePeakDbfs, preset) }
    MixCard {
        MetricRow(
            label = "响度",
            value = report?.let { GainMath.format(it.lufs) } ?: "—",
            unit = "LUFS",
            active = advice?.basis == GainBasis.LUFS
        )
        Spacer(Modifier.height(8.dp))
        MetricRow(
            label = "峰值",
            value = report?.let { GainMath.format(it.truePeakDbfs) } ?: "—",
            unit = "dBFS",
            active = advice?.basis == GainBasis.PEAK
        )

        if (analyzing) {
            Spacer(Modifier.height(10.dp))
            Text(
                if (total > 1) "正在分析 $step / $total" else "正在分析",
                color = M.Muted, fontSize = 11.5.sp
            )
        }

        Spacer(Modifier.height(14.dp))
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            GainPreset.entries.forEach { p ->
                PresetChip(
                    preset = p,
                    suggested = report?.let { GainMath.suggestedGainDb(it.lufs, it.truePeakDbfs, p) },
                    selected = p == preset,
                    onClick = { onPreset(p) }
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Text("预期调整", color = M.Muted, fontSize = 11.5.sp)
            Spacer(Modifier.weight(1f))
            Mono(GainMath.gainText(gainDb), size = 19f, color = M.Accent, weight = FontWeight.SemiBold)
        }
        Slider(
            value = gainDb.toFloat(),
            onValueChange = { onGain(it.toDouble()) },
            valueRange = GainMath.MIN_GAIN_DB.toFloat()..GainMath.MAX_GAIN_DB.toFloat(),
            steps = 71,
            colors = SliderDefaults.colors(
                thumbColor = M.Accent,
                activeTrackColor = M.Accent,
                inactiveTrackColor = M.Line
            )
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Mono("${GainMath.MIN_GAIN_DB.toInt()} dB", size = 10f, color = M.Muted)
            Spacer(Modifier.weight(1f))
            if (report != null) Text(
                "恢复建议", color = M.Accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { onReset() }
                    .padding(horizontal = 4.dp, vertical = 4.dp)
            )
            Spacer(Modifier.weight(1f))
            Mono("+${GainMath.MAX_GAIN_DB.toInt()} dB", size = 10f, color = M.Muted)
        }

        Spacer(Modifier.height(10.dp))
        MixButton(
            when (preview) {
                is GainPreviewUi.Building -> "正在生成试听…"
                is GainPreviewUi.Ready -> "重新生成试听"
                else -> "试听 10 秒"
            },
            primary = false,
            enabled = !analyzing && !(preview is GainPreviewUi.Building),
            onClick = onPreview
        )
        if (preview is GainPreviewUi.Failed) {
            Hint(preview.message, Modifier.padding(top = 8.dp), color = M.Accent)
        }
    }
}

@Composable
private fun MetricRow(label: String, value: String, unit: String, active: Boolean) {
    val color = if (active) M.Accent else M.Muted
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .background(if (active) M.AccentSoft else Color.Transparent)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.weight(1f))
        Mono(value, size = 13f, color = color, weight = FontWeight.SemiBold)
        Spacer(Modifier.width(4.dp))
        Text(unit, color = color, fontSize = 10.5.sp)
    }
}

@Composable
private fun PresetChip(
    preset: GainPreset,
    suggested: Double?,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        Modifier.clip(RoundedCornerShape(10.dp))
            .background(if (selected) M.AccentSoft else M.Surface2)
            .border(1.dp, if (selected) M.Accent else M.Line, RoundedCornerShape(10.dp))
            .clickable { onClick() }.padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            preset.label, color = if (selected) M.Accent else M.Ink,
            fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1
        )
        Spacer(Modifier.width(6.dp))
        Mono(
            suggested?.let { GainMath.gainText(it) } ?: GainMath.targetText(preset),
            size = 10f, color = if (selected) M.Accent else M.Muted
        )
    }
}
