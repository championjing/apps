package com.mixva.app.domain.match

import com.mixva.app.domain.model.WavCandidate
import org.junit.Assert.*
import org.junit.Test

class MatchUseCaseTest {
    private val use = MatchUseCase()

    @Test fun `ranks by absolute time difference`() {
        val video = 1_000_000L
        val c = listOf(
            WavCandidate("a.wav", "u-a", video + 5000),
            WavCandidate("b.wav", "u-b", video - 1000),
            WavCandidate("c.wav", "u-c", null)
        )
        assertEquals(listOf("b.wav", "a.wav"), use.rank(video, c).map { it.fileName })
    }

    @Test fun `drops candidates without timestamp`() {
        val video = 1L
        val c = listOf(WavCandidate("x.wav", "u", null))
        assertTrue(use.rank(video, c).isEmpty())
    }

    @Test fun `limits to five`() {
        val video = 0L
        val c = (1..8).map { WavCandidate("c$it.wav", "u$it", it * 1000L) }
        assertEquals(5, use.rank(video, c).size)
    }

    @Test fun `empty input yields empty`() {
        assertTrue(use.rank(0L, emptyList()).isEmpty())
    }
}
