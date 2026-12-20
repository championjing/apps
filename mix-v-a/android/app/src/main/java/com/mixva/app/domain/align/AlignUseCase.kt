package com.mixva.app.domain.align

import kotlin.math.roundToInt

class AlignUseCase(
    private val maxLagMs: Int = 200_000,
    private val coarseHz: Int = 1000
) : AlignPort {

    fun align(refSamples: ShortArray, micSamples: ShortArray, sampleRate: Int): AlignResult =
        align(refSamples, micSamples, sampleRate, null, 10_000)

    override fun align(
        refSamples: ShortArray,
        micSamples: ShortArray,
        sampleRate: Int,
        seedOffsetMs: Int?,
        searchRadiusMs: Int
    ): AlignResult {
        require(sampleRate > 0 && sampleRate % coarseHz == 0) { "sampleRate must be a multiple of $coarseHz" }
        if (refSamples.isEmpty() || micSamples.isEmpty()) return AlignResult(0, 0.0, AlignGrade.LOW)
        val factor = sampleRate / coarseHz
        val ref = DoubleArray(refSamples.size) { refSamples[it].toDouble() }
        val mic = DoubleArray(micSamples.size) { micSamples[it].toDouble() }
        val refD = Aligner.downsample(ref, factor)
        val micD = Aligner.downsample(mic, factor)
        if (refD.isEmpty() || micD.isEmpty()) return AlignResult(0, 0.0, AlignGrade.LOW)

        val shortC = minOf(refD.size, micD.size)
        val absOverlapC = (MIN_OVERLAP_MS * coarseHz / 1000).coerceAtMost(shortC)
        val fullOverlapC = maxOf(absOverlapC, (shortC * 0.5).toInt())
        val seedOverlapC = maxOf(absOverlapC, (shortC * 0.15).toInt())
        val maxLagC = maxLagMs * coarseHz / 1000

        var best: Pair<Int, Double>? = null
        if (seedOffsetMs != null) {
            val seedC = (seedOffsetMs.toLong() * coarseHz / 1000).toInt()
            val radC = (searchRadiusMs.toLong().coerceAtLeast(1000) * coarseHz / 1000).toInt()
            val lo = maxOf(-maxLagC, seedC - radC)
            val hi = minOf(maxLagC, seedC + radC)
            best = locate(ref, mic, refD, micD, factor, lo, hi, seedOverlapC)
        }
        if (best == null || best.second < RETRY_CONFIDENCE) {
            val full = locate(ref, mic, refD, micD, factor, -maxLagC, maxLagC, fullOverlapC)
            if (best == null || full.second > best.second) best = full
        }

        val lag = best.first
        val confidence = best.second
        val offsetMs = (lag.toDouble() * 1000.0 / sampleRate).roundToInt()
        return AlignResult(offsetMs, confidence, AlignGrade.of(confidence))
    }

    /** 粗定位（降采样）后，在全采样率上于粗峰附近细化。 */
    private fun locate(
        ref: DoubleArray,
        mic: DoubleArray,
        refD: DoubleArray,
        micD: DoubleArray,
        factor: Int,
        loCoarse: Int,
        hiCoarse: Int,
        minOverlapCoarse: Int
    ): Pair<Int, Double> {
        if (loCoarse > hiCoarse) return 0 to 0.0
        val coarse = Aligner.bestLagSamples(refD, micD, loCoarse, hiCoarse, minOverlapCoarse)
        val center = coarse * factor
        val radius = factor * REFINE_RADIUS_MS
        val lag = Aligner.bestLagInRange(ref, mic, center - radius, center + radius)
        return lag to Aligner.ncc(ref, mic, lag)
    }

    companion object {
        private const val REFINE_RADIUS_MS = 16
        private const val MIN_OVERLAP_MS = 1500
        private const val RETRY_CONFIDENCE = 0.25
    }
}
