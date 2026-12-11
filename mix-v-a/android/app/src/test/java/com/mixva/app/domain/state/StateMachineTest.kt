package com.mixva.app.domain.state
import org.junit.Assert.*
import org.junit.Test
class StateMachineTest {
    @Test fun `export transitions`() {
        assertEquals(ExportState.EXPORTING, ExportState.QUEUED.next())
        assertEquals(ExportState.EXPORTED, ExportState.EXPORTING.next())
        assertEquals(ExportState.FAILED, ExportState.EXPORTING.fail())
        assertEquals(ExportState.QUEUED, ExportState.FAILED.retry())
        assertNull(ExportState.EXPORTED.next())
    }
    @Test fun `save transitions`() {
        assertEquals(SaveState.SAVING, SaveState.PENDING.next())
        assertEquals(SaveState.SAVED, SaveState.SAVING.next())
        assertEquals(SaveState.FAILED, SaveState.SAVING.fail())
        assertEquals(SaveState.PENDING, SaveState.FAILED.retry())
        assertNull(SaveState.SAVED.next())
    }
}
