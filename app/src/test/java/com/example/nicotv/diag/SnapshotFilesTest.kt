package com.example.nicotv.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class SnapshotFilesTest {
    private val jst = TimeZone.getTimeZone("Asia/Tokyo")

    @Test fun fileNameUsesLocalTime() {
        assertEquals("logcat-20261207-151522.txt.gz", SnapshotFiles.fileName(1_796_624_122_769L, jst))
        assertTrue(SnapshotFiles.isSnapshotName(SnapshotFiles.fileName(0, jst)))
    }

    @Test fun onlySnapshotNamesCount() {
        assertTrue(SnapshotFiles.isSnapshotName("logcat-20261207-151522.txt.gz"))
        assertFalse(SnapshotFiles.isSnapshotName("logcat-20261207-151522.txt.gz.tmp"))
        assertFalse(SnapshotFiles.isSnapshotName("journal.txt"))
        assertFalse(SnapshotFiles.isSnapshotName("journal.1.txt"))
    }

    @Test fun keepsTheNewestThree() {
        val names = listOf(
            "logcat-20261205-090000.txt.gz", "journal.txt", "logcat-20261207-151522.txt.gz",
            "logcat-20261206-235959.txt.gz", "logcat-20261207-000001.txt.gz", "logcat-20261101-120000.txt.gz",
            "journal.1.txt", "logcat-20261207-151522.txt.gz.tmp",
        )
        assertEquals(
            listOf("logcat-20261205-090000.txt.gz", "logcat-20261101-120000.txt.gz"),
            SnapshotFiles.namesToDelete(names),
        )
        assertEquals("logcat-20261207-151522.txt.gz", SnapshotFiles.newestFirst(names).first())
    }

    @Test fun nothingToDeleteBelowTheLimit() {
        assertEquals(emptyList<String>(), SnapshotFiles.namesToDelete(listOf("logcat-20261207-151522.txt.gz", "journal.txt")))
        assertEquals(emptyList<String>(), SnapshotFiles.namesToDelete(emptyList()))
    }

    @Test fun autoSnapshotIsRateLimitedToOncePerTenMinutes() {
        val g = MinIntervalGate(10 * 60_000L)
        assertTrue(g.tryAcquire(1_000))
        assertFalse(g.tryAcquire(1_001))
        assertFalse(g.tryAcquire(1_000 + 599_999))
        assertTrue(g.tryAcquire(1_000 + 600_000))
        assertFalse(g.tryAcquire(1_000 + 600_001)) // the window restarts at the last grant
    }
}
