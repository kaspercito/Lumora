package com.lagradost.cloudstream3.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackBufferTest {
    private fun buffer(tv: Boolean = true, low: Boolean = false, bytes: Long = 0, ms: Long = 0) =
        PlaybackBuffer(tv, low, bytes, ms, -1, 50000, 50000, 1000, 2000)

    @Test fun phoneDefaults() {
        val b = buffer(tv = false, low = true)
        assertEquals(-1, b.targetBytes)
        assertEquals(30000, b.backMs)
        assertEquals(50000, b.maxMs)
    }

    @Test fun tvDefaults() {
        assertEquals(64 * 1024 * 1024, buffer().targetBytes)
        assertEquals(5000, buffer().backMs)
        val b = buffer(low = true)
        assertEquals(32 * 1024 * 1024, b.targetBytes)
        assertEquals(0, b.backMs)
        assertEquals(25000, b.maxMs)
    }

    @Test fun shortBuffer() {
        assertEquals(10000, buffer(ms = 10000).minMs)
        assertEquals(2000, buffer(ms = 1).maxMs)
        assertEquals(2000, buffer(ms = 1).minMs)
    }

    @Test fun explicitSettings() {
        val b = buffer(low = true, bytes = 16777216, ms = 90000)
        assertEquals(16777216, b.targetBytes)
        assertEquals(90000, b.maxMs)
        assertEquals(50000, b.minMs)
        assertEquals(Int.MAX_VALUE, buffer(ms = Long.MAX_VALUE).maxMs)
        assertEquals(Int.MAX_VALUE, buffer(bytes = Long.MAX_VALUE).targetBytes)
    }
}
