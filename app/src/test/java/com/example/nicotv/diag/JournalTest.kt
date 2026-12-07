package com.example.nicotv.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class JournalTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun journal(dir: File?, max: Long = 1_000_000L) =
        Journal(dirProvider = { dir }, pid = 77, maxBytes = max, clock = { 1_796_624_122_769L })

    @Test fun writesOneLinePerEventInOrder() {
        val dir = File(tmp.root, "diag")
        val j = journal(dir)
        j.log("PROC_START", listOf("version" to "0.1.0"))
        j.log("VIDEO_WATCH_OK", listOf("title" to "multi\nline title"))
        j.close()
        val lines = File(dir, "journal.txt").readLines()
        assertEquals(2, lines.size)
        assertTrue(lines[0], lines[0].matches(Regex("""\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.\d{3}[+-]\d\d:\d\d pid=77 PROC_START version=0\.1\.0""")))
        assertTrue(lines[1], lines[1].endsWith("""VIDEO_WATCH_OK title="multi\nline title""""))
    }

    @Test fun previousRunsLastLineIsRecorded() {
        val dir = tmp.newFolder("d")
        File(dir, "journal.txt").writeText("old line one\nVIDEO_RELEASE video=sm1\n")
        val j = journal(dir)
        j.log("PROC_START", emptyList())
        j.close()
        val lines = File(dir, "journal.txt").readLines()
        assertEquals("old line one", lines[0])
        assertTrue(lines[2], lines[2].contains("PROC_START"))
        assertTrue(lines[3], lines[3].contains("PREV_RUN_LAST") && lines[3].contains("VIDEO_RELEASE video=sm1"))
    }

    @Test fun rotatesWhileRunning() {
        val dir = tmp.newFolder("r")
        val j = journal(dir, max = 600)
        repeat(30) { j.log("EV", listOf("n" to it)) }
        j.close()
        assertTrue(File(dir, "journal.1.txt").isFile)
        assertTrue(File(dir, "journal.txt").length() <= 600)
        assertTrue(File(dir, "journal.1.txt").length() <= 600)
        assertEquals(setOf("journal.txt", "journal.1.txt"), dir.list()!!.toSet())
    }

    @Test fun ioFailuresNeverEscape() {
        val blocker = tmp.newFile("not-a-dir")
        val j = journal(File(blocker, "diag")) // mkdirs fails: a file is in the way
        j.log("PROC_START", emptyList())
        j.log("VIDEO_ERROR", emptyList())
        j.flush()
        j.close() // no exception is the assertion
        val noStorage = journal(null)
        noStorage.log("X", emptyList())
        noStorage.close()
    }

    @Test fun diagWithoutSinkIsANoOp() {
        Diag.sink = null
        Diag.log("ANYTHING", "k" to "v")
        val j = journal(tmp.newFolder("s"))
        Diag.sink = j
        try {
            Diag.log("VIA_DIAG", "k" to 1)
            j.flush()
        } finally {
            Diag.sink = null
        }
        j.close()
    }
}
