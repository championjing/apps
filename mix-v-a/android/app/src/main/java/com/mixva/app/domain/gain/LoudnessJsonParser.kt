package com.mixva.app.domain.gain

object LoudnessJsonParser {
    private val lufs = Regex("\"input_i\"\\s*:\\s*\"([^\"]+)\"")
    private val peak = Regex("\"input_tp\"\\s*:\\s*\"([^\"]+)\"")

    fun parse(output: String, durationMs: Long): LoudnessSample? {
        val i = lufs.find(output)?.groupValues?.get(1)?.let { parseNumber(it) } ?: return null
        val tp = peak.find(output)?.groupValues?.get(1)?.let { parseNumber(it) } ?: -99.0
        return LoudnessSample(i, tp, durationMs)
    }

    private fun parseNumber(raw: String): Double? {
        val v = raw.trim().lowercase()
        if (v == "-inf" || v == "inf" || v == "nan") return null
        return v.toDoubleOrNull()
    }
}
