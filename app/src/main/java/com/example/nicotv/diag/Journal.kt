package com.example.nicotv.diag

import android.util.Log
import java.io.File
import java.util.TimeZone
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private const val TAG = "NicoDiag"

/**
 * Persistent playback diagnostics journal: append-only text lines on app-specific external storage
 * (`Android/data/<package>/files/diag/journal.txt`, readable with `adb pull` on Android 10 without root).
 *
 * [log] only formats one line (timestamp taken now) and hands it to a single low-priority writer thread; the caller
 * never touches the disk. Each line is written with one `write()` (nothing buffered in the process); fsync is at most
 * every [syncIntervalMs] (a delayed sync is scheduled for lines written in between), immediately for urgent events
 * ([SyncGate.isUrgent]). Every I/O problem is swallowed (logged to logcat), the app never fails because of this.
 */
class Journal(
    /** Called on the writer thread; null (no storage) disables the journal. */
    private val dirProvider: () -> File?,
    private val pid: Int,
    private val maxBytes: Long = JournalFile.DEFAULT_MAX_BYTES,
    syncIntervalMs: Long = 10_000L,
    private val clock: () -> Long = System::currentTimeMillis,
    private val monotonicMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val executor: ScheduledExecutorService = defaultExecutor(),
) : DiagSink {
    private val gate = SyncGate(syncIntervalMs)
    private val pending = AtomicInteger(0)
    private val dropped = AtomicInteger(0)

    // Writer-thread state.
    private var file: JournalFile? = null
    private var disabled = false
    private var syncScheduled = false
    private var failures = 0

    override fun log(event: String, fields: List<Pair<String, Any?>>) {
        val now = clock()
        val line = DiagFormat.line(now, TimeZone.getDefault(), pid, event, fields)
        if (pending.incrementAndGet() > MAX_PENDING) {
            pending.decrementAndGet()
            dropped.incrementAndGet()
            return
        }
        val urgent = SyncGate.isUrgent(event)
        try {
            executor.execute { try { write(line, urgent) } finally { pending.decrementAndGet() } }
        } catch (e: Exception) { // rejected after close()
            pending.decrementAndGet()
        }
    }

    /** Waits (bounded) until everything logged so far is written and synced. For crashes and tests. */
    fun flush(timeoutMs: Long = 1_000L) {
        try {
            executor.submit { syncNow() }.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
        }
    }

    fun close() {
        flush()
        try { executor.submit { file?.close(); file = null }.get(1, TimeUnit.SECONDS) } catch (_: Exception) {}
        executor.shutdown()
    }

    private fun write(line: String, urgent: Boolean) {
        if (disabled) return
        try {
            var f = file
            var first = false
            var prev: String? = null
            if (f == null) {
                val dir = dirProvider()
                if (dir == null) {
                    disabled = true
                    Log.w(TAG, "no external storage: journal disabled")
                    return
                }
                dir.mkdirs()
                f = JournalFile(dir, maxBytes)
                prev = f.lastLine()
                file = f
                first = true
            }
            val lost = dropped.getAndSet(0)
            f.append(line)
            if (first && prev != null) {
                f.append(DiagFormat.line(clock(), TimeZone.getDefault(), pid, "PREV_RUN_LAST", listOf("line" to prev)))
            }
            if (lost > 0) {
                f.append(DiagFormat.line(clock(), TimeZone.getDefault(), pid, "JOURNAL_DROPPED", listOf("count" to lost)))
            }
            if (gate.onWrite(monotonicMs(), urgent)) f.sync() else scheduleSync()
        } catch (e: Exception) {
            onFailure(e)
        }
    }

    private fun scheduleSync() {
        if (syncScheduled) return
        syncScheduled = true
        try {
            executor.schedule({
                syncScheduled = false
                syncNow()
            }, gate.delayUntilDue(monotonicMs()).coerceAtLeast(1), TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            syncScheduled = false
        }
    }

    private fun syncNow() {
        if (!gate.dirty) return
        try {
            file?.sync()
            gate.markSynced(monotonicMs())
        } catch (e: Exception) {
            onFailure(e)
        }
    }

    private fun onFailure(e: Exception) {
        file?.reset()
        failures++
        if (failures <= 3 || failures % 100 == 0) Log.w(TAG, "journal write failed ($failures)", e)
    }

    companion object {
        private const val MAX_PENDING = 2000

        fun defaultExecutor(): ScheduledExecutorService = ScheduledThreadPoolExecutor(1) { r ->
            Thread(r, "diag-journal").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
        }.apply {
            setKeepAliveTime(10, TimeUnit.SECONDS)
            allowCoreThreadTimeOut(true)
        }
    }
}
