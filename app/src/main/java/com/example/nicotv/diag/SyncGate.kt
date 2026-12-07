package com.example.nicotv.diag

/**
 * fsync policy for the journal: at most one fsync per [intervalMs], except for urgent events (errors, process start),
 * which sync immediately. Pure; times are monotonic milliseconds.
 */
class SyncGate(private val intervalMs: Long = 10_000L) {
    private var lastSyncMs = Long.MIN_VALUE
    var dirty = false
        private set

    /** A line was written. Returns true when the caller must fsync now. */
    fun onWrite(nowMs: Long, urgent: Boolean): Boolean {
        dirty = true
        if (urgent || lastSyncMs == Long.MIN_VALUE || nowMs - lastSyncMs >= intervalMs) {
            markSynced(nowMs)
            return true
        }
        return false
    }

    fun markSynced(nowMs: Long) {
        lastSyncMs = nowMs
        dirty = false
    }

    /** How long until unsynced data is due for an fsync (0 when due now). */
    fun delayUntilDue(nowMs: Long): Long =
        if (lastSyncMs == Long.MIN_VALUE) 0 else (lastSyncMs + intervalMs - nowMs).coerceAtLeast(0)

    companion object {
        /**
         * Events that are fsynced immediately: the user may unplug the TV right after them. Decoder init/release
         * are the key evidence for the stuck-decoder investigation and only happen a few times per playback.
         */
        fun isUrgent(event: String): Boolean =
            event == "PROC_START" || event.contains("ERROR") || event.contains("FAIL") ||
                event.contains("CRASH") || event.startsWith("SNAPSHOT") || event.startsWith("DECODER_")
    }
}
