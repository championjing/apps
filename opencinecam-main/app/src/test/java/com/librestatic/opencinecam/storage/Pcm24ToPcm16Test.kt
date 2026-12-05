/* SPDX-License-Identifier: Apache-2.0 */
package com.librestatic.opencinecam.storage

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class Pcm24ToPcm16Test {
    private fun source(vararg samples: Int): ByteArray = ByteArray(samples.size * 3).also { bytes ->
        samples.forEachIndexed { index, sample ->
            bytes[index * 3] = sample.toByte()
            bytes[index * 3 + 1] = (sample shr 8).toByte()
            bytes[index * 3 + 2] = (sample shr 16).toByte()
        }
    }

    private fun convert(vararg samples: Int): ShortArray {
        val sink = ByteBuffer.allocate(samples.size * 2)
        val bytes = pcm24ToPcm16(source(*samples), sink, samples.size)
        assertEquals(samples.size * 2, bytes)
        val shorts = ShortArray(samples.size)
        sink.order(ByteOrder.LITTLE_ENDIAN).flip()
        repeat(samples.size) { shorts[it] = sink.short }
        return shorts
    }

    @Test fun roundsToNearest() {
        assertArrayEquals(shortArrayOf(0, 1, 0, 0), convert(0, 0x80, 0x7F, -0x80))
    }

    @Test fun keepsTheFullScaleEnds() {
        assertArrayEquals(shortArrayOf(Short.MAX_VALUE, Short.MIN_VALUE), convert(0x7F_FFFF, -0x80_0000))
    }

    @Test fun writesLittleEndian() {
        val sink = ByteBuffer.allocate(2)
        pcm24ToPcm16(source(0x01_0000), sink, 1)
        assertEquals(0x00, sink.get(0).toInt() and 0xff)
        assertEquals(0x01, sink.get(1).toInt() and 0xff)
    }
}
