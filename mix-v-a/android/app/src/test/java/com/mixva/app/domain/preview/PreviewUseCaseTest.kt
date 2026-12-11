package com.mixva.app.domain.preview

import com.mixva.app.domain.media.MediaPort
import com.mixva.app.domain.media.MediaResult
import com.mixva.app.domain.media.ProbeInfo
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PreviewUseCaseTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakeMedia : MediaPort {
        val commands = mutableListOf<List<String>>()
        var ok = true
        override suspend fun run(args: List<String>, durationMs: Long, onProgress: suspend (Int) -> Unit): MediaResult {
            commands += args; return MediaResult(ok)
        }
        override suspend fun probe(path: String): ProbeInfo? = ProbeInfo(10_000, true)
    }

    @Test fun `builds three clips`() = runTest {
        val media = FakeMedia()
        val clips = PreviewUseCase(media, tmp.root).build("v.mp4", "m.wav", 120, 5_000, 12)
        assertNotNull(clips)
        assertTrue(clips!!.original.endsWith("original.m4a"))
        assertTrue(clips.mic.endsWith("mic.m4a"))
        assertTrue(clips.mixed.endsWith("mixed.m4a"))
        assertEquals(3, media.commands.size)
        assertTrue(media.commands[2].any { it.contains("amix=inputs=2:duration=longest") })
        val mixed = media.commands[2]
        assertEquals("5.000", mixed[2])
        assertEquals("4.880", mixed[6])
    }

    @Test fun `returns null when any command fails`() = runTest {
        val media = FakeMedia().apply { ok = false }
        assertNull(PreviewUseCase(media, tmp.root).build("v.mp4", "m.wav", 0, 0, 12))
    }
}
