package com.example.nicotv.diag

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.example.nicotv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPOutputStream

private const val TAG = "NicoDiag"

/**
 * Saves the system log (`logcat -d`, optionally `dumpsys media.resource_manager`) into
 * `diag/logcat-<yyyyMMdd-HHmmss>.txt.gz`, keeping the 3 newest. Needs `READ_LOGS` (and `DUMP` for the dumpsys section),
 * granted once from a PC with `adb shell pm grant`. Everything is bounded in time and size, runs on IO and never throws.
 */
class LogSnapshotter(context: Context) {
    private val app = context.applicationContext
    private val mutex = Mutex()
    private val autoGate = MinIntervalGate(AUTO_INTERVAL_MS)

    sealed interface Result {
        data class Saved(val file: File, val bytes: Long, val withDump: Boolean, val truncated: Boolean) : Result
        data object NoPermission : Result
        /** Automatic capture skipped: rate-limited (once per 10 minutes) or another capture is running. */
        data object Skipped : Result
        data class Failed(val message: String) : Result
    }

    val dir: File? get() = DiagPaths.dir(app)

    fun hasLogPermission() = app.checkSelfPermission(PERMISSION_READ_LOGS) == PackageManager.PERMISSION_GRANTED
    private fun hasDumpPermission() = app.checkSelfPermission(PERMISSION_DUMP) == PackageManager.PERMISSION_GRANTED

    /** Newest snapshot on disk, or null. Touches the disk: call off the main thread. */
    fun latest(): File? {
        val d = dir ?: return null
        val names = d.list()?.toList() ?: return null
        return SnapshotFiles.newestFirst(names).firstOrNull()?.let { File(d, it) }
    }

    /** User-requested snapshot (Settings button): not rate-limited. */
    suspend fun captureNow(reason: String): Result = mutex.withLock { run(reason) }

    /** Automatic snapshot on a decoder failure: at most once per 10 minutes, never queued behind another capture. */
    suspend fun captureAuto(reason: String): Result {
        if (!hasLogPermission()) {
            Diag.log("SNAPSHOT_SKIP", "reason" to reason, "why" to "no_permission")
            return Result.NoPermission
        }
        if (!autoGate.tryAcquire(SystemClock.elapsedRealtime())) {
            Diag.log("SNAPSHOT_SKIP", "reason" to reason, "why" to "rate_limited")
            return Result.Skipped
        }
        if (!mutex.tryLock()) return Result.Skipped
        try {
            return run(reason)
        } finally {
            mutex.unlock()
        }
    }

    private suspend fun run(reason: String): Result {
        if (!hasLogPermission()) return Result.NoPermission
        // NonCancellable: leaving the player screen must not abandon a half-written snapshot.
        return withContext(NonCancellable + Dispatchers.IO) {
            try {
                val r = capture(reason)
                if (r is Result.Saved) {
                    Diag.log("SNAPSHOT_SAVED", "file" to r.file.name, "bytes" to r.bytes, "reason" to reason, "dump" to r.withDump, "truncated" to r.truncated)
                } else if (r is Result.Failed) {
                    Diag.log("SNAPSHOT_FAILED", "reason" to reason, "msg" to r.message)
                }
                r
            } catch (e: Throwable) {
                Log.w(TAG, "snapshot failed", e)
                Diag.log("SNAPSHOT_FAILED", "reason" to reason, "exc" to e.javaClass.simpleName, "msg" to e.message)
                Result.Failed(e.javaClass.simpleName)
            }
        }
    }

    private suspend fun capture(reason: String): Result {
        val d = dir ?: return Result.Failed("保存先がありません")
        d.mkdirs()
        val now = System.currentTimeMillis()
        val target = File(d, SnapshotFiles.fileName(now, TimeZone.getDefault()))
        val tmp = File(d, target.name + ".tmp")
        var truncated = false
        var withDump = false
        try {
            FileOutputStream(tmp).use { fos ->
                GZIPOutputStream(fos, 8192).use { gz ->
                    gz.write(
                        ("# NicoTV diagnostic snapshot\n# time=${DiagFormat.timestamp(now, TimeZone.getDefault())} reason=$reason " +
                            "pid=${android.os.Process.myPid()} app=${BuildConfig.VERSION_NAME} sdk=${Build.VERSION.SDK_INT} " +
                            "device=${Build.MANUFACTURER} ${Build.MODEL}\n").toByteArray(),
                    )
                    gz.write("===== logcat -d -v threadtime -b main,system,crash,events =====\n".toByteArray())
                    val log = runCommand(LOGCAT, gz, MAX_LOGCAT_BYTES, LOGCAT_TIMEOUT_MS)
                    if (log != null) { truncated = true; gz.write("\n[snapshot truncated: $log]\n".toByteArray()) }
                    if (hasDumpPermission()) {
                        gz.write("\n===== dumpsys media.resource_manager =====\n".toByteArray())
                        val dump = runCommand(DUMPSYS, gz, MAX_DUMP_BYTES, DUMP_TIMEOUT_MS)
                        if (dump != null) gz.write("\n[dumpsys truncated: $dump]\n".toByteArray())
                        withDump = true
                    }
                    gz.finish()
                    // Sync before gz.use{} closes fos (syncing a closed fd throws SyncFailedException).
                    // Best effort: a failed fsync must not throw away an otherwise complete snapshot.
                    runCatching { fos.fd.sync() }.onFailure { Log.w(TAG, "snapshot fsync failed: $it") }
                }
            }
            if (!tmp.renameTo(target)) return Result.Failed("ファイルを作成できません")
        } finally {
            if (tmp.exists()) tmp.delete()
        }
        prune(d)
        return Result.Saved(target, target.length(), withDump, truncated)
    }

    private fun prune(d: File) {
        val names = d.list()?.toList() ?: return
        for (n in SnapshotFiles.namesToDelete(names)) File(d, n).delete()
    }

    /**
     * Runs [cmd], copying stdout+stderr to [out]. Returns null when it finished normally, or the reason it was cut
     * (size limit / timeout). A watchdog thread kills the process at the deadline, which also unblocks the read.
     */
    private fun runCommand(cmd: List<String>, out: OutputStream, maxBytes: Long, timeoutMs: Long): String? {
        val proc = try {
            ProcessBuilder(cmd).redirectErrorStream(true).start()
        } catch (e: Exception) {
            out.write("(could not run ${cmd.first()}: ${e.javaClass.simpleName})\n".toByteArray())
            return null
        }
        val timedOut = AtomicBoolean(false)
        val watchdog = Thread {
            try {
                Thread.sleep(timeoutMs)
                timedOut.set(true)
                proc.destroy()
            } catch (_: InterruptedException) {
            }
        }.apply { isDaemon = true; start() }
        try {
            proc.outputStream.close()
            val cut = copyLimited(proc.inputStream, out, maxBytes)
            return when {
                cut -> "size limit ${maxBytes / 1024} KiB"
                timedOut.get() -> "timeout ${timeoutMs / 1000}s"
                else -> null
            }
        } catch (e: java.io.IOException) {
            if (timedOut.get()) return "timeout ${timeoutMs / 1000}s"
            throw e
        } finally {
            watchdog.interrupt()
            proc.destroy()
        }
    }

    /** Copies at most [max] bytes; returns true when the limit stopped the copy. */
    private fun copyLimited(input: InputStream, out: OutputStream, max: Long): Boolean {
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) return false
            val take = minOf(n.toLong(), max - total).toInt()
            out.write(buf, 0, take)
            total += take
            if (total >= max) return true
        }
    }

    companion object {
        const val PERMISSION_READ_LOGS = "android.permission.READ_LOGS"
        const val PERMISSION_DUMP = "android.permission.DUMP"
        const val AUTO_INTERVAL_MS = 10 * 60_000L
        private const val LOGCAT_TIMEOUT_MS = 20_000L
        private const val DUMP_TIMEOUT_MS = 10_000L
        private const val MAX_LOGCAT_BYTES = 16L * 1024 * 1024
        private const val MAX_DUMP_BYTES = 2L * 1024 * 1024
        private val LOGCAT = listOf("logcat", "-d", "-v", "threadtime", "-b", "main,system,crash,events")
        private val DUMPSYS = listOf("dumpsys", "media.resource_manager")
    }
}

object DiagPaths {
    /** `/sdcard/Android/data/<package>/files/diag`, or null when external storage is unavailable. */
    fun dir(context: Context): File? =
        context.applicationContext.getExternalFilesDir(null)?.let { File(it, "diag") }
}
