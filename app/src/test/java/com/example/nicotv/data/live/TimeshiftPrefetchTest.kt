package com.example.nicotv.data.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TimeshiftPrefetchTest {
    @Test fun followsNextAndKeepsAheadOfPlayback() {
        val p = TimeshiftPrefetch(startAtSec = 1_000, endAtSec = 5_000)
        assertTrue(p.needsFetch(1_000)) // first window always
        assertEquals(0L, p.onAnswer(1_060))
        assertEquals(1_060L, p.fetchedUntilSec)
        assertFalse(p.needsFetch(1_000)) // 60 s ahead
        assertTrue(p.needsFetch(1_040)) // < 30 s ahead
    }

    @Test fun anEmptyAnswerBeforeTheEndIsRetriedFromTheSamePoint() {
        val p = TimeshiftPrefetch(startAtSec = 1_000, endAtSec = 5_000)
        p.onAnswer(1_060)
        val waits = listOf(p.onAnswer(null), p.onAnswer(1_060), p.onAnswer(null), p.onAnswer(null), p.onAnswer(null), p.onAnswer(null), p.onAnswer(null))
        assertEquals(listOf(5_000L, 10_000L, 15_000L, 20_000L, 25_000L, 30_000L, 30_000L), waits) // bounded
        assertFalse(p.exhausted)
        assertEquals(1_060L, p.fetchedUntilSec)
        assertTrue(p.needsFetch(1_050))
        // Progress again resets the backoff.
        assertEquals(0L, p.onAnswer(1_120))
        assertEquals(5_000L, p.onAnswer(null))
    }

    @Test fun onlyTheProgramEndExhausts() {
        val p = TimeshiftPrefetch(startAtSec = 1_000, endAtSec = 1_100)
        p.onAnswer(1_100)
        assertTrue(p.exhausted)
        assertEquals(0L, p.onAnswer(null))
        assertFalse(p.needsFetch(1_090))
        // Unknown end: never exhausted, keeps retrying.
        val q = TimeshiftPrefetch(startAtSec = 1_000, endAtSec = null)
        assertEquals(5_000L, q.onAnswer(null))
        assertFalse(q.exhausted)
        assertTrue(q.needsFetch(1_000))
    }
}
