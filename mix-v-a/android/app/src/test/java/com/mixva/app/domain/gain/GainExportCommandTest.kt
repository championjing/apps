package com.mixva.app.domain.gain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GainExportCommandTest {
    @Test fun `original audio gain keeps video and limits peaks`() {
        val args = GainExportCommand.build("in.mp4", 8.0, 12_000, "out.mp4")
        assertTrue(args.containsAll(listOf("-map", "0:v:0")))
        assertTrue(args.contains("0:a:0"))
        val v = args.indexOf("-c:v")
        assertEquals("copy", args[v + 1])
        val af = args[args.indexOf("-af") + 1]
        assertTrue(af.contains("volume=8.0dB"))
        assertTrue(af.contains("alimiter"))
        assertEquals("12.000", args[args.indexOf("-t") + 1])
    }

    @Test fun `negative gain stays signed`() {
        assertTrue(GainExportCommand.audioFilter(-3.5).contains("volume=-3.5dB"))
    }

    @Test fun `preview is ten seconds from middle`() {
        val args = GainExportCommand.preview("in.mp4", 6.0, 5_000, "preview.mp4")
        assertEquals("5.000", args[args.indexOf("-ss") + 1])
        assertEquals("10", args[args.indexOf("-t") + 1])
        assertEquals("10", GainExportCommand.PREVIEW_SECONDS.toString())
    }

    @Test fun `preview start clamps for short videos`() {
        assertEquals(0L, GainExportCommand.previewStartMs(4_000))
        assertEquals(5_000L, GainExportCommand.previewStartMs(20_000))
        assertEquals(25_000L, GainExportCommand.previewStartMs(60_000))
    }
}
