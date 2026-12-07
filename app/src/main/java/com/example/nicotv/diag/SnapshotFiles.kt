package com.example.nicotv.diag

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Naming and retention of the system-log snapshots in the diag folder (pure JVM). */
object SnapshotFiles {
    const val KEEP = 3
    private const val PREFIX = "logcat-"
    private const val SUFFIX = ".txt.gz"
    private val NAME = Regex("""logcat-\d{8}-\d{6}\.txt\.gz""")

    /** `logcat-20261207-151522.txt.gz` (local time of [tz]). */
    fun fileName(timeMs: Long, tz: TimeZone): String {
        val f = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT)
        f.timeZone = tz
        return PREFIX + f.format(Date(timeMs)) + SUFFIX
    }

    fun isSnapshotName(name: String) = NAME.matches(name)

    /** Newest first. */
    fun newestFirst(names: Collection<String>): List<String> = names.filter(::isSnapshotName).sortedDescending()

    /** Snapshots beyond the newest [keep] (names sort chronologically); other files are never listed. */
    fun namesToDelete(names: Collection<String>, keep: Int = KEEP): List<String> = newestFirst(names).drop(keep)
}

/** At most one acquisition per [intervalMs] (the automatic snapshot on decoder failure: once per 10 minutes). */
class MinIntervalGate(private val intervalMs: Long) {
    private var last: Long? = null

    @Synchronized
    fun tryAcquire(nowMs: Long): Boolean {
        val l = last
        if (l != null && nowMs - l < intervalMs) return false
        last = nowMs
        return true
    }
}
