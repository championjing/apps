package com.mixva.app.domain.align

import com.mixva.app.domain.media.PcmPort
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AlignCoordinatorTest {
    private class FakePcm(
        var videoAudio: Boolean = true,
        var ref: ShortArray? = ShortArray(16_000) { 1 },
        var mic: ShortArray? = ShortArray(16_000) { 1 }
    ) : PcmPort {
        override suspend fun extract(path: String, startMs: Long, endMs: Long): ShortArray? =
            if (path.startsWith("v")) ref else mic
        override suspend fun hasAudio(path: String): Boolean = videoAudio
    }

    private class FakeAligner(var result: AlignResult) : AlignPort {
        override fun align(
            refSamples: ShortArray,
            micSamples: ShortArray,
            sampleRate: Int,
            seedOffsetMs: Int?,
            searchRadiusMs: Int
        ) = result
    }

    private fun coord(pcm: PcmPort, a: AlignPort) = AlignCoordinator(pcm, a)

    @Test fun `high confidence is ok`() = runTest {
        val out = coord(FakePcm(), FakeAligner(AlignResult(120, 0.9, AlignGrade.HIGH)))
            .align("v.mp4", "m.wav", 10_000)
        assertEquals(AlignOutcome.Ok(120, 0.9, AlignGrade.HIGH), out)
    }

    @Test fun `low confidence needs refine`() = runTest {
        val out = coord(FakePcm(), FakeAligner(AlignResult(50, 0.4, AlignGrade.LOW)))
            .align("v.mp4", "m.wav", 10_000)
        assertTrue(out is AlignOutcome.NeedsRefine)
    }

    @Test fun `uncorrelated signals reported no overlap`() = runTest {
        val out = coord(FakePcm(), FakeAligner(AlignResult(0, 0.01, AlignGrade.LOW)))
            .align("v.mp4", "m.wav", 10_000)
        assertEquals(AlignOutcome.NoOverlap, out)
    }

    @Test fun `mic decode failure reported`() = runTest {
        val out = coord(FakePcm(mic = null), FakeAligner(AlignResult(0, 0.9, AlignGrade.HIGH)))
            .align("v.mp4", "m.wav", 10_000)
        assertEquals(AlignOutcome.DecodeFailed, out)
    }

    @Test fun `no video audio reports no video audio`() = runTest {
        val out = coord(FakePcm(videoAudio = false), FakeAligner(AlignResult(0, 0.9, AlignGrade.HIGH)))
            .align("v.mp4", "m.wav", 10_000)
        assertEquals(AlignOutcome.NoVideoAudio, out)
    }

    @Test fun `decode failure reported`() = runTest {
        val out = coord(FakePcm(ref = null), FakeAligner(AlignResult(0, 0.9, AlignGrade.HIGH)))
            .align("v.mp4", "m.wav", 10_000)
        assertEquals(AlignOutcome.DecodeFailed, out)
    }

    @Test fun `offset beyond duration is no overlap`() = runTest {
        val out = coord(FakePcm(), FakeAligner(AlignResult(12_000, 0.9, AlignGrade.HIGH)))
            .align("v.mp4", "m.wav", 10_000)
        assertEquals(AlignOutcome.NoOverlap, out)
    }
}
