package com.example.nicotv.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncGateTest {
    @Test fun firstWriteSyncsThenAtMostEveryInterval() {
        val g = SyncGate(10_000)
        assertTrue(g.onWrite(0, urgent = false))
        assertFalse(g.onWrite(1, urgent = false))
        assertFalse(g.onWrite(9_999, urgent = false))
        assertTrue(g.dirty)
        assertEquals(1_000, g.delayUntilDue(9_000))
        assertTrue(g.onWrite(10_000, urgent = false))
        assertFalse(g.dirty)
    }

    @Test fun urgentAlwaysSyncs() {
        val g = SyncGate(10_000)
        g.onWrite(0, false)
        assertTrue(g.onWrite(5, urgent = true))
        assertTrue(g.onWrite(6, urgent = true))
        assertFalse(g.onWrite(7, urgent = false)) // the urgent sync restarted the window
    }

    @Test fun delayedSyncCoversTheTail() {
        val g = SyncGate(10_000)
        g.onWrite(0, false)
        g.onWrite(100, false) // dirty, not synced
        assertEquals(9_900, g.delayUntilDue(100))
        assertEquals(0, g.delayUntilDue(20_000))
        g.markSynced(10_000)
        assertFalse(g.dirty)
    }

    @Test fun whichEventsAreUrgent() {
        assertTrue(SyncGate.isUrgent("PROC_START"))
        assertTrue(SyncGate.isUrgent("VIDEO_ERROR"))
        assertTrue(SyncGate.isUrgent("DECODER_INIT"))
        assertTrue(SyncGate.isUrgent("DECODER_RELEASE"))
        assertTrue(SyncGate.isUrgent("LIVE_SOCKET_FAIL"))
        assertTrue(SyncGate.isUrgent("CRASH"))
        assertTrue(SyncGate.isUrgent("SNAPSHOT_SAVED"))
        assertFalse(SyncGate.isUrgent("VIDEO_OPEN"))
    }
}
