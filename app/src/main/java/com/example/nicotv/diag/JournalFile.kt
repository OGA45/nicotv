package com.example.nicotv.diag

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

/**
 * Append-only journal file with one-generation rotation (pure JVM, not thread-safe: the [Journal] writer thread owns it).
 * `journal.txt` is rotated to `journal.1.txt` (replacing the old one) before a write that would exceed [maxBytes].
 */
class JournalFile(private val dir: File, private val maxBytes: Long = DEFAULT_MAX_BYTES) {
    private val current = File(dir, CURRENT)
    private val old = File(dir, OLD)
    private var out: FileOutputStream? = null
    private var size = 0L

    /** Last line of the existing journal (what the previous process wrote last), or null. Call before the first [append]. */
    fun lastLine(): String? {
        if (!current.isFile) return null
        return RandomAccessFile(current, "r").use { f ->
            val len = f.length()
            if (len == 0L) return null
            val n = minOf(len, 2048L).toInt()
            val buf = ByteArray(n)
            f.seek(len - n)
            f.readFully(buf)
            String(buf, Charsets.UTF_8).trimEnd('\n', '\r').substringAfterLast('\n').takeIf { it.isNotEmpty() }
        }
    }

    fun append(line: String) {
        val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
        val stream = open()
        if (shouldRotate(size, bytes.size, maxBytes)) {
            rotate()
            append(bytes)
        } else {
            stream.write(bytes)
            size += bytes.size
        }
    }

    private fun append(bytes: ByteArray) {
        open().write(bytes)
        size += bytes.size
    }

    /** fsync. */
    fun sync() {
        out?.fd?.sync()
    }

    fun close() {
        try { out?.close() } finally { out = null }
    }

    /** Drops the stream after an I/O error so the next [append] reopens the file. */
    fun reset() {
        try { out?.close() } catch (_: Exception) {}
        out = null
    }

    private fun open(): FileOutputStream {
        out?.let { return it }
        dir.mkdirs()
        size = current.length()
        return FileOutputStream(current, true).also { out = it }
    }

    private fun rotate() {
        close()
        old.delete()
        if (!current.renameTo(old)) current.delete() // never let the journal grow without bound
        size = 0
        open()
    }

    companion object {
        const val CURRENT = "journal.txt"
        const val OLD = "journal.1.txt"
        const val DEFAULT_MAX_BYTES = 1_000_000L

        /** Rotate before a write that would push a non-empty file past [max]. */
        fun shouldRotate(currentSize: Long, incoming: Int, max: Long): Boolean =
            currentSize > 0 && currentSize + incoming > max
    }
}
