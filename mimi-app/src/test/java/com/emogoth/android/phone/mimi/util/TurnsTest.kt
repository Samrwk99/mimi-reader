package com.emogoth.android.phone.mimi.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnsTest {
    @Test
    fun requestsGoOneAtATimeWithTheirSpacing() {
        val turns = Turns(1_000)
        listOf("a", "b", "c").forEach(turns::join)

        assertEquals(0, turns.take("a", 10_000))
        assertEquals(1_000, turns.take("b", 10_000))
        assertEquals(1, turns.take("b", 10_999))
        assertTrue("c waits for b", turns.take("c", 11_000) > 0)
        assertEquals(0, turns.take("b", 11_000))
        assertEquals(1_000, turns.take("c", 11_000))
        assertEquals("nobody asked for a while", 0, turns.take("c", 20_000))
    }

    @Test
    fun aCancelledRequestTakesNoTurn() {
        val turns = Turns(1_000)
        listOf("a", "left", "b").forEach(turns::join)
        assertEquals(0, turns.take("a", 10_000))
        turns.leave("a")
        turns.leave("left")
        assertEquals(0, turns.take("b", 11_000))
    }

    @Test
    fun onlyThe4chanApiWaitsASecond() {
        assertEquals(1_000L, ApiRequestLimiter.MIN_REQUEST_INTERVAL_MILLIS)
        assertTrue(ApiRequestLimiter.isLimited("A.4CDN.ORG"))
        assertFalse(ApiRequestLimiter.isLimited("i.4cdn.org"))
        assertFalse(ApiRequestLimiter.isLimited("archived.moe"))
    }
}
