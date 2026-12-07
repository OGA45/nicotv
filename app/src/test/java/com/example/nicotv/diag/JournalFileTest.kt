package com.example.nicotv.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class JournalFileTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun rotationDecision() {
        assertFalse(JournalFile.shouldRotate(0, 5_000_000, 1000)) // an empty file never rotates (one huge line still lands)
        assertFalse(JournalFile.shouldRotate(900, 100, 1000))
        assertTrue(JournalFile.shouldRotate(900, 101, 1000))
        assertTrue(JournalFile.shouldRotate(1000, 1, 1000))
    }

    @Test fun appendsLinesAndRotatesKeepingOneOldFile() {
        val dir = File(tmp.root, "diag") // does not exist yet
        val jf = JournalFile(dir, maxBytes = 100)
        val line = "x".repeat(39) // 40 bytes with newline
        jf.append("a" + line); jf.append("b" + line) // 80 bytes
        assertEquals(listOf("a$line", "b$line"), File(dir, "journal.txt").readLines())
        jf.append("c" + line) // 120 > 100 -> rotate first
        assertEquals(listOf("a$line", "b$line"), File(dir, "journal.1.txt").readLines())
        assertEquals(listOf("c$line"), File(dir, "journal.txt").readLines())
        jf.append("d" + line); jf.append("e" + line) // rotate again: the previous old file is replaced
        assertEquals(listOf("c$line", "d$line"), File(dir, "journal.1.txt").readLines())
        assertEquals(listOf("e$line"), File(dir, "journal.txt").readLines())
        assertEquals(setOf("journal.txt", "journal.1.txt"), dir.list()!!.toSet())
        jf.close()
    }

    @Test fun sizeIsRestoredFromAnExistingFile() {
        val dir = tmp.newFolder("d")
        File(dir, "journal.txt").writeText("y".repeat(95) + "\n") // 96 bytes from an earlier process
        val jf = JournalFile(dir, maxBytes = 100)
        jf.append("new line")
        assertEquals("new line", File(dir, "journal.txt").readText().trim())
        assertEquals(96L, File(dir, "journal.1.txt").length())
        jf.close()
    }

    @Test fun lastLineOfThePreviousRun() {
        val dir = tmp.newFolder("e")
        val jf = JournalFile(dir)
        assertNull(jf.lastLine())
        File(dir, "journal.txt").writeText("first\nsecond\nlast 日本語\n")
        assertEquals("last 日本語", jf.lastLine())
        File(dir, "journal.txt").writeText("")
        assertNull(jf.lastLine())
        // a line longer than the tail window is still returned (truncated at its start)
        File(dir, "journal.txt").writeText("z".repeat(5000) + "\n")
        assertEquals(2047, jf.lastLine()!!.length)
    }

    @Test fun surviveAFailedWriteAndReopen() {
        val dir = tmp.newFolder("f")
        val jf = JournalFile(dir)
        jf.append("one")
        jf.reset() // what the writer does after an I/O error
        jf.append("two")
        assertEquals(listOf("one", "two"), File(dir, "journal.txt").readLines())
        jf.close()
    }
}
