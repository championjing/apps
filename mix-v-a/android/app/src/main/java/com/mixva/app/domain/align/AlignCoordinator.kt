package com.mixva.app.domain.align

import com.mixva.app.domain.media.PcmPort

class AlignCoordinator(
    private val pcm: PcmPort,
    private val aligner: AlignPort,
    private val sampleRate: Int = 16_000,
    private val windowMs: Long = 90_000
) {
    suspend fun align(
        videoPath: String,
        micPath: String,
        durationMs: Long,
        seedOffsetMs: Long? = null
    ): AlignOutcome {
        if (!pcm.hasAudio(videoPath)) return AlignOutcome.NoVideoAudio
        val ref = pcm.extract(videoPath, 0, minOf(durationMs, windowMs)) ?: return AlignOutcome.DecodeFailed
        val mic = pcm.extract(micPath, 0, windowMs * 2) ?: return AlignOutcome.DecodeFailed
        if (ref.isEmpty() || mic.isEmpty()) return AlignOutcome.DecodeFailed
        val r = aligner.align(ref, mic, sampleRate, seedOffsetMs?.toInt(), SEED_RADIUS_MS)
        val refLenMs = ref.size * 1000L / sampleRate
        val micLenMs = mic.size * 1000L / sampleRate
        val offset = r.offsetMs.toLong()
        val overlapStart = maxOf(0L, offset)
        val overlapEnd = minOf(refLenMs, micLenMs + offset)
        if (overlapEnd - overlapStart <= 0L) return AlignOutcome.NoOverlap
        if (r.confidence < MIN_CONFIDENCE) return AlignOutcome.NoOverlap
        return if (r.confidence < REFINE_THRESHOLD) AlignOutcome.NeedsRefine(r.offsetMs, r.confidence)
        else AlignOutcome.Ok(r.offsetMs, r.confidence, r.grade)
    }

    companion object {
        const val REFINE_THRESHOLD = 0.55
        const val MIN_CONFIDENCE = 0.05
        private const val SEED_RADIUS_MS = 10_000
    }
}
