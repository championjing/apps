package com.mixva.app.domain.export

import org.junit.Assert.*
import org.junit.Test

class ExportCommandTest {
    @Test fun `zero offset pads audio`() {
        val c = ExportCommand.build("v.mp4", "m.wav", 0, 10_000, "/o.mp4")
        assertTrue(c.containsAll(listOf("-c:v", "copy", "-c:a", "aac", "-b:a", "320k")))
        assertEquals("apad", c[c.indexOf("-af") + 1])
        assertEquals("10.000", c[c.indexOf("-t") + 1])
        assertFalse(c.contains("-shortest"))
    }

    @Test fun `positive offset uses adelay`() {
        val c = ExportCommand.build("v.mp4", "m.wav", 12486, 10_000, "/o.mp4")
        assertEquals("adelay=12486:all=1,apad", c[c.indexOf("-af") + 1])
    }

    @Test fun `negative offset seeks mic before input`() {
        val c = ExportCommand.build("v.mp4", "m.wav", -800, 10_000, "/o.mp4")
        val ssAt = c.indexOf("-ss")
        assertTrue(ssAt > 0)
        assertEquals("0.800", c[ssAt + 1])
        assertTrue(ssAt < c.indexOf("m.wav"))
        assertEquals("apad", c[c.indexOf("-af") + 1])
    }

    @Test fun `file name prefixes original name`() {
        assertEquals("MixVA_VID_1.mp4", ExportCommand.fileName("VID_1"))
    }

    @Test fun `base name strips prefix and legacy offset suffix`() {
        assertEquals("VID_1", ExportCommand.baseName("VID_1.mp4"))
        assertEquals("VID_1", ExportCommand.baseName("MixVA_VID_1.mp4"))
        assertEquals("VID_1", ExportCommand.baseName("VID_1_mic_p12486ms.mp4"))
        assertEquals("VID_1", ExportCommand.baseName("MixVA_VID_1_mic_n800ms.mp4"))
    }

    @Test fun `command string quotes args with spaces`() {
        val s = ExportCommand.toCommandString(listOf("-i", "/a b/v.mp4", "-y"))
        assertEquals("'-i' '/a b/v.mp4' '-y'", s)
    }
}
