package com.mixva.app.media

import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import com.mixva.app.domain.gain.GainMath
import com.mixva.app.domain.gain.LoudnessJsonParser
import com.mixva.app.domain.gain.LoudnessReport
import com.mixva.app.domain.gain.LoudnessSample
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.coroutines.coroutineContext

class LoudnessAnalyzer {
    suspend fun analyze(
        input: String,
        durationMs: Long,
        onStep: (Int, Int) -> Unit = { _, _ -> }
    ): LoudnessReport = withContext(Dispatchers.IO) {
        require(durationMs > 0) { "无法读取视频时长" }
        val ranges = sampleRanges(durationMs)
        val samples = ArrayList<LoudnessSample>()
        ranges.forEachIndexed { index, (startMs, lengthMs) ->
            coroutineContext.ensureActive()
            onStep(index + 1, ranges.size)
            val args = listOf(
                "-y",
                "-ss", sec(startMs), "-t", sec(lengthMs),
                "-i", input, "-vn",
                "-af", "loudnorm=I=-16:TP=-1.5:LRA=11:print_format=json",
                "-f", "null", "-"
            )
            val session = FFmpegKit.executeWithArguments(args.toTypedArray())
            if (!ReturnCode.isSuccess(session.returnCode)) return@forEachIndexed
            LoudnessJsonParser.parse(session.output ?: "", lengthMs)?.let { samples += it }
        }
        GainMath.combine(samples) ?: throw IllegalStateException("无法分析这段视频的响度")
    }

    private fun sec(ms: Long): String = String.format(Locale.US, "%.3f", ms / 1000.0)

    companion object {
        const val SEGMENT_MS = 15_000L
        private const val SHORT_FORM_MS = 60_000L

        fun sampleRanges(durationMs: Long): List<Pair<Long, Long>> {
            if (durationMs <= SHORT_FORM_MS) return listOf(0L to durationMs)
            val length = SEGMENT_MS.coerceAtMost(durationMs)
            val lastStart = (durationMs - length).coerceAtLeast(0)
            return listOf(0.2, 0.5, 0.8).map { fraction ->
                val start = (durationMs * fraction).toLong().coerceIn(0, lastStart)
                start to length
            }
        }
    }
}
