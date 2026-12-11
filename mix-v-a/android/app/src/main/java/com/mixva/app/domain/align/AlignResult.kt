package com.mixva.app.domain.align

enum class AlignGrade {
    HIGH, MEDIUM, LOW;

    companion object {
        fun of(confidence: Double): AlignGrade = when {
            confidence >= 0.80 -> HIGH
            confidence >= 0.55 -> MEDIUM
            else -> LOW
        }
    }
}

data class AlignResult(val offsetMs: Int, val confidence: Double, val grade: AlignGrade)
