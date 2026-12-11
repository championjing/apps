package com.mixva.app.domain.align

sealed interface AlignOutcome {
    data class Ok(val offsetMs: Int, val confidence: Double, val grade: AlignGrade) : AlignOutcome
    data class NeedsRefine(val offsetMs: Int, val confidence: Double) : AlignOutcome
    data object NoOverlap : AlignOutcome
    data object NoVideoAudio : AlignOutcome
    data object DecodeFailed : AlignOutcome
}
