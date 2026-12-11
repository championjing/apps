package com.mixva.app.domain.align

import kotlin.math.roundToInt

class AlignUseCase(
    private val maxLagMs: Int = 90_000,
    private val coarseHz: Int = 1000
) : AlignPort {
    override fun align(refSamples: ShortArray, micSamples: ShortArray, sampleRate: Int): AlignResult {
        require(sampleRate > 0 && sampleRate % coarseHz == 0) { "sampleRate must be a multiple of $coarseHz" }
        val factor = sampleRate / coarseHz
        val ref = DoubleArray(refSamples.size) { refSamples[it].toDouble() }
        val mic = DoubleArray(micSamples.size) { micSamples[it].toDouble() }
        val maxLagCoarse = maxLagMs * coarseHz / 1000
        val coarse = Aligner.bestLagSamples(
            Aligner.downsample(ref, factor),
            Aligner.downsample(mic, factor),
            maxLagCoarse
        )
        val center = coarse * factor
        val radius = factor * 4
        val lag = Aligner.bestLagInRange(ref, mic, center - radius, center + radius)
        val confidence = Aligner.ncc(ref, mic, lag)
        val offsetMs = (lag.toDouble() * 1000.0 / sampleRate).roundToInt()
        return AlignResult(offsetMs, confidence, AlignGrade.of(confidence))
    }
}
