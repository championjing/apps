package com.mixva.app.domain.export

import com.mixva.app.domain.media.MediaPort
import com.mixva.app.domain.media.MediaResult
import com.mixva.app.domain.media.ProbeInfo
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ExportUseCaseTest {
    private class FakeMedia : MediaPort {
        var result = MediaResult(true)
        var probeInfo: ProbeInfo? = ProbeInfo(10_000, true)
        val commands = mutableListOf<List<String>>()
        override suspend fun run(args: List<String>, durationMs: Long, onProgress: suspend (Int) -> Unit): MediaResult {
            commands += args; onProgress(50); return result
        }
        override suspend fun probe(path: String): ProbeInfo? = probeInfo
    }

    private fun input(offset: Int = 0) = ExportInput(
        recordId = 1, videoPath = "/v.mp4", micPath = "/m.wav",
        offsetMs = offset, durationMs = 10_000, videoBaseName = "VID_1"
    )

    @Test fun `success writes expected output path`() = runTest {
        val media = FakeMedia()
        val out = ExportUseCase(media, "/out").export(input(12486)) {}
        assertTrue(out is ExportOutcome.Exported)
        assertEquals("/out/VID_1_mic_p12486ms.mp4", (out as ExportOutcome.Exported).path)
        assertEquals("adelay=12486:all=1,apad", media.commands.single().let { it[it.indexOf("-af") + 1] })
    }

    @Test fun `ffmpeg failure is classified`() = runTest {
        val media = FakeMedia().apply { result = MediaResult(false, "No space left on device", true) }
        val out = ExportUseCase(media, "/out").export(input()) {}
        assertTrue(out is ExportOutcome.Failed)
        assertTrue((out as ExportOutcome.Failed).retryable)
    }

    @Test fun `probe mismatch fails validation`() = runTest {
        val media = FakeMedia().apply { probeInfo = null }
        val out = ExportUseCase(media, "/out").export(input()) {}
        assertTrue(out is ExportOutcome.Failed)
        assertTrue((out as ExportOutcome.Failed).retryable)
    }
}
