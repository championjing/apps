package com.mixva.app.domain.preview

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PreviewControllerTest {
    @Test fun `debounces rapid offsets`() = runTest {
        val built = mutableListOf<Int>()
        val c = PreviewController(this) { built += it }
        c.onOffsetChanged(10)
        c.onOffsetChanged(20)
        c.onOffsetChanged(30)
        advanceTimeBy(299)
        assertTrue(built.isEmpty())
        advanceTimeBy(2)
        assertEquals(listOf(30), built)
    }
}
