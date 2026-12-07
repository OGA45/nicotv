package com.example.nicotv.diag

/** Where diagnostic events go. Pure interface so JVM-only code (data/live) can log without Android. */
interface DiagSink {
    fun log(event: String, fields: List<Pair<String, Any?>>)
}

/**
 * Process-wide entry point: `Diag.log("EVENT", "key" to value, …)`. A no-op until [sink] is installed (AppContainer
 * installs the [Journal]), so unit tests and JVM code never touch the disk. Never throws.
 *
 * Privacy: never pass URLs, cookies, tokens or account data. Video / program ids and titles are fine.
 */
object Diag {
    @Volatile
    var sink: DiagSink? = null

    fun log(event: String, vararg fields: Pair<String, Any?>) {
        val s = sink ?: return
        try {
            s.log(event, fields.asList())
        } catch (_: Throwable) {
            // diagnostics must never break the app
        }
    }
}
