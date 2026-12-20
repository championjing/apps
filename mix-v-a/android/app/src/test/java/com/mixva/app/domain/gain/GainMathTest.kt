package com.mixva.app.domain.gain

import com.mixva.app.domain.gain.GainBasis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class GainMathTest {
    @Test fun `peak in range keeps original volume even if lufs is low`() {
        assertEquals(0.0, GainMath.suggestedGainDb(-24.0, -4.0, GainPreset.ORAL), 0.001)
        assertEquals(0.0, GainMath.suggestedGainDb(-30.0, -6.0, GainPreset.VLOG), 0.001)
    }

    @Test fun `lufs in range keeps original volume even if peak is low`() {
        assertEquals(0.0, GainMath.suggestedGainDb(-16.0, -20.0, GainPreset.ORAL), 0.001)
        assertEquals(0.0, GainMath.suggestedGainDb(-20.0, -24.0, GainPreset.VLOG), 0.001)
    }

    @Test fun `both out of range picks the smaller adjustment`() {
        // 口播：LUFS 差 5 dB，峰值差 8 dB，选 LUFS
        assertEquals(5.0, GainMath.suggestedGainDb(-24.0, -15.0, GainPreset.ORAL), 0.001)
        // Vlog：LUFS 差 1 dB，峰值差 6 dB，选 LUFS
        assertEquals(1.0, GainMath.suggestedGainDb(-24.0, -15.0, GainPreset.VLOG), 0.001)
        // 口播：峰值差 1 dB、LUFS 差 5 dB，选峰值
        assertEquals(1.0, GainMath.suggestedGainDb(-24.0, -8.0, GainPreset.ORAL), 0.001)
    }

    @Test fun `advice reports the driving metric`() {
        assertEquals(GainBasis.PEAK, GainMath.advise(-24.0, -4.0, GainPreset.ORAL).basis)
        assertEquals(GainBasis.LUFS, GainMath.advise(-16.0, -20.0, GainPreset.ORAL).basis)
        assertEquals(GainBasis.LUFS, GainMath.advise(-24.0, -15.0, GainPreset.ORAL).basis)
        assertEquals(GainBasis.LUFS, GainMath.advise(-24.0, -15.0, GainPreset.VLOG).basis)
        assertEquals(GainBasis.PEAK, GainMath.advise(-24.0, -8.0, GainPreset.ORAL).basis)
    }

    @Test fun `suggested gain rounds to half db`() {
        assertEquals(3.5, GainMath.suggestedGainDb(-24.9, -10.4, GainPreset.ORAL), 0.001)
    }

    @Test fun `too hot peak is reduced even when lufs is fine`() {
        assertEquals(-1.5, GainMath.suggestedGainDb(-16.0, 0.0, GainPreset.ORAL), 0.001)
    }

    @Test fun `gain is clamped`() {
        assertEquals(24.0, GainMath.suggestedGainDb(-60.0, -60.0, GainPreset.ORAL), 0.001)
        assertEquals(-12.0, GainMath.suggestedGainDb(10.0, 20.0, GainPreset.ORAL), 0.001)
    }

    @Test fun `combine averages energy weighted`() {
        val report = GainMath.combine(
            listOf(
                LoudnessSample(-20.0, -3.0, 15_000),
                LoudnessSample(-20.0, -2.0, 15_000),
                LoudnessSample(-20.0, -4.0, 15_000)
            )
        )
        assertNotNull(report)
        assertEquals(-20.0, report!!.lufs, 0.01)
        assertEquals(-2.0, report.truePeakDbfs, 0.001)
        assertEquals(3, report.segmentCount)
    }

    @Test fun `combine ignores invalid samples`() {
        assertNull(GainMath.combine(emptyList()))
        assertNull(GainMath.combine(listOf(LoudnessSample(Double.NEGATIVE_INFINITY, -1.0, 1000))))
    }

    @Test fun `level text follows target`() {
        assertEquals("偏小", GainMath.levelText(-30.0, GainPreset.ORAL))
        assertEquals("接近目标", GainMath.levelText(-18.0, GainPreset.ORAL))
        assertEquals("偏大", GainMath.levelText(-10.0, GainPreset.ORAL))
    }

    @Test fun `parses ffmpeg loudnorm json`() {
        val output = """
            [Parsed_loudnorm_0 @ 0x1] 
            {
                "input_i" : "-23.45",
                "input_tp" : "-2.10",
                "input_lra" : "4.20",
                "input_thresh" : "-33.70"
            }
        """.trimIndent()
        val sample = LoudnessJsonParser.parse(output, 15_000)
        assertNotNull(sample)
        assertEquals(-23.45, sample!!.lufs, 0.001)
        assertEquals(-2.10, sample.truePeakDbfs, 0.001)
        assertEquals(15_000, sample.durationMs)
    }

    @Test fun `silence json is not usable`() {
        assertNull(LoudnessJsonParser.parse("\"input_i\" : \"-inf\"", 1000))
    }
}
