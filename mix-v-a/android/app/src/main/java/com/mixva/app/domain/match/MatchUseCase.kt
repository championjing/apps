package com.mixva.app.domain.match

import com.mixva.app.domain.model.WavCandidate
import kotlin.math.abs

class MatchUseCase(private val limit: Int = 5) {
    fun rank(videoTimestampMs: Long, candidates: List<WavCandidate>): List<WavCandidate> =
        candidates
            .filter { it.timestampMs != null }
            .sortedBy { abs(it.timestampMs!! - videoTimestampMs) }
            .take(limit)
}
