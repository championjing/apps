package com.mixva.app.domain.match

import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class TimestampParserTest {
    private val p = TimestampParser()

    @Test fun `parses VID underscore with seconds`() {
        assertEquals(epoch(2026, 12, 10, 9, 30, 45), p.parse("VID_20261210_093045.mp4"))
    }

    @Test fun `parses DJI prefix`() {
        assertEquals(epoch(2026, 12, 10, 9, 30, 33), p.parse("DJI_20261210_093033.WAV"))
    }

    @Test fun `parses without VID and without seconds`() {
        assertEquals(epoch(2026, 12, 10, 9, 30, 0), p.parse("20261210-0930.wav"))
    }

    @Test fun `parses compact with underscore`() {
        assertEquals(epoch(2026, 1, 2, 3, 4, 5), p.parse("20260102_030405.WAV"))
    }

    @Test fun `parses timestamp after device prefix with digits`() {
        assertEquals(epoch(2026, 12, 12, 21, 57, 18), p.parse("TX01_MIC019_20261212_215718_orig.wav"))
    }

    @Test fun `parses timestamp in folder style name`() {
        assertEquals(epoch(2026, 10, 24, 7, 59, 18), p.parse("TX_MIC001_20261024_075918"))
    }

    @Test fun `parses timestamp not at start`() {
        assertEquals(epoch(2026, 12, 10, 9, 30, 45), p.parse("录音_备份_20261210_093045_v2.wav"))
    }

    @Test fun `returns null for non timestamp name`() {
        assertNull(p.parse("recording.wav"))
    }

    @Test fun `returns null for impossible date`() {
        assertNull(p.parse("20261399_999999.wav"))
    }

    private fun epoch(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int): Long =
        ZonedDateTime.of(y, mo, d, h, mi, s, 0, ZoneId.systemDefault()).toInstant().toEpochMilli()
}
