package com.mixva.app.domain.align

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class AlignUseCaseTest {
    private val use = AlignUseCase(maxLagMs = 500)

    private fun noise(n: Int, seed: Long = 7L): ShortArray {
        val r = java.util.Random(seed)
        return ShortArray(n) { (r.nextInt(4000) - 2000).toShort() }
    }

    @Test fun `positive offset detected within 5ms`() {
        val sr = 16000
        val ref = noise(sr * 2)
        val mic = ref.copyOfRange(1920, ref.size)
        val r = use.align(ref, mic, sr)
        assertTrue("offset=${r.offsetMs}", abs(r.offsetMs - 120) <= 5)
        assertEquals(AlignGrade.HIGH, r.grade)
    }

    @Test fun `negative offset detected within 5ms`() {
        val sr = 16000
        val ref = noise(sr * 2)
        val mic = ShortArray(1280) + ref
        val r = use.align(ref, mic, sr)
        assertTrue("offset=${r.offsetMs}", abs(r.offsetMs + 80) <= 5)
        assertEquals(AlignGrade.HIGH, r.grade)
    }

    @Test fun `fractional millisecond offset still within 5ms`() {
        val sr = 16000
        val ref = noise(sr * 2)
        val mic = ref.copyOfRange(1837, ref.size)
        val r = use.align(ref, mic, sr)
        assertTrue("offset=${r.offsetMs}", abs(r.offsetMs - 115) <= 5)
    }

    @Test fun `seed narrows search and finds nearby offset`() {
        val sr = 16000
        val ref = noise(sr * 2, 3)
        val mic = ref.copyOfRange(6400, ref.size)
        val r = use.align(ref, mic, sr, seedOffsetMs = 380, searchRadiusMs = 300)
        assertTrue("offset=${r.offsetMs}", abs(r.offsetMs - 400) <= 5)
    }

    @Test fun `wrong seed falls back to full search`() {
        val sr = 16000
        val ref = noise(sr * 2, 3)
        val mic = ref.copyOfRange(6400, ref.size)
        val r = use.align(ref, mic, sr, seedOffsetMs = 30_000, searchRadiusMs = 300)
        assertTrue("offset=${r.offsetMs}", abs(r.offsetMs - 400) <= 5)
    }

    @Test fun `unrelated signals grade low`() {
        val sr = 16000
        val r = use.align(noise(sr, 1), noise(sr, 2), sr)
        assertTrue("conf=${r.confidence}", r.confidence < 0.55)
        assertEquals(AlignGrade.LOW, r.grade)
    }

    @Test fun `confidence grading thresholds`() {
        assertEquals(AlignGrade.HIGH, AlignGrade.of(0.80))
        assertEquals(AlignGrade.MEDIUM, AlignGrade.of(0.55))
        assertEquals(AlignGrade.LOW, AlignGrade.of(0.5499))
    }
}
