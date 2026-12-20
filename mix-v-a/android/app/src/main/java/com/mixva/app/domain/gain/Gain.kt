package com.mixva.app.domain.gain

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

enum class GainPreset(val label: String, val targetLufs: Double, val peakMinDbfs: Double) {
    ORAL("口播", -16.0, -7.0),
    VLOG("Vlog", -20.0, -9.0)
}

enum class GainBasis { LUFS, PEAK }

data class GainAdvice(val gainDb: Double, val basis: GainBasis)

data class LoudnessSample(val lufs: Double, val truePeakDbfs: Double, val durationMs: Long)

data class LoudnessReport(
    val lufs: Double,
    val truePeakDbfs: Double,
    val segmentCount: Int
)

object GainMath {
    const val MIN_GAIN_DB = -12.0
    const val MAX_GAIN_DB = 24.0
    const val LIMIT_LINEAR = 0.841
    const val LUFS_TOLERANCE_DB = 3.0
    const val PEAK_MAX_DBFS = -1.5

    fun combine(samples: List<LoudnessSample>): LoudnessReport? {
        val valid = samples.filter { it.durationMs > 0 && it.lufs.isFinite() }
        if (valid.isEmpty()) return null
        val weight = valid.sumOf { it.durationMs.toDouble() }
        val energy = valid.sumOf { s ->
            val w = s.durationMs / weight
            w * 10.0.pow(s.lufs / 10.0)
        }
        val lufs = 10.0 * log10(energy)
        return LoudnessReport(
            lufs = lufs,
            truePeakDbfs = valid.maxOf { it.truePeakDbfs },
            segmentCount = valid.size
        )
    }

    /**
     * 同时参考响度和数字峰值：任一值已落在合适范围内就不动原音量；
     * 两个都不合适时，只做刚好能让其中一个进入范围的最小调整。
     */
    fun advise(lufs: Double, truePeakDbfs: Double, preset: GainPreset): GainAdvice {
        // 峰值接近 0 dBFS 时必须先压下来，避免削波。
        if (truePeakDbfs.isFinite() && truePeakDbfs > PEAK_MAX_DBFS) {
            val gain = roundHalf((PEAK_MAX_DBFS - truePeakDbfs).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB))
            return GainAdvice(gain, GainBasis.PEAK)
        }
        val lufsLow = preset.targetLufs - LUFS_TOLERANCE_DB
        val lufsHigh = preset.targetLufs + LUFS_TOLERANCE_DB
        val lufsOk = lufs.isFinite() && lufs in lufsLow..lufsHigh
        val peakOk = truePeakDbfs.isFinite() && truePeakDbfs in preset.peakMinDbfs..PEAK_MAX_DBFS
        if (lufsOk) return GainAdvice(0.0, GainBasis.LUFS)
        if (peakOk) return GainAdvice(0.0, GainBasis.PEAK)

        val lufsGain = when {
            lufs < lufsLow -> lufsLow - lufs
            lufs > lufsHigh -> lufsHigh - lufs
            else -> 0.0
        }
        val peakGain = when {
            truePeakDbfs < preset.peakMinDbfs -> preset.peakMinDbfs - truePeakDbfs
            truePeakDbfs > PEAK_MAX_DBFS -> PEAK_MAX_DBFS - truePeakDbfs
            else -> 0.0
        }
        val candidates = listOf(lufsGain to GainBasis.LUFS, peakGain to GainBasis.PEAK)
            .filter { it.first != 0.0 && it.first.isFinite() }
        val chosen = candidates.minByOrNull { abs(it.first) }
            ?: return GainAdvice(0.0, GainBasis.LUFS)
        return GainAdvice(
            roundHalf(chosen.first.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)),
            chosen.second
        )
    }

    fun suggestedGainDb(lufs: Double, truePeakDbfs: Double, preset: GainPreset): Double =
        advise(lufs, truePeakDbfs, preset).gainDb

    private fun roundHalf(db: Double): Double = (db * 2).roundToInt() / 2.0

    fun gainText(db: Double): String {
        val rounded = ((db * 2).roundToInt() / 2.0)
        val text = String.format(java.util.Locale.US, "%.1f", rounded)
        return if (rounded >= 0) "+$text dB" else "$text dB"
    }

    fun format(db: Double): String {
        if (!db.isFinite()) return "—"
        val rounded = (db * 10).roundToInt() / 10.0
        return if (abs(rounded - rounded.roundToInt()) < 0.05) rounded.roundToInt().toString()
        else String.format(java.util.Locale.US, "%.1f", rounded)
    }

    fun levelText(lufs: Double, preset: GainPreset): String = when {
        lufs < preset.targetLufs - LUFS_TOLERANCE_DB -> "偏小"
        lufs > preset.targetLufs + LUFS_TOLERANCE_DB -> "偏大"
        else -> "接近目标"
    }

    fun targetText(preset: GainPreset): String =
        "${preset.targetLufs.roundToInt()} LUFS"
}
