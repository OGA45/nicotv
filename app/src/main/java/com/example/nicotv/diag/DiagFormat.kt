package com.example.nicotv.diag

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Journal line format (pure JVM):
 * `2026-12-07T15:15:22.769+09:00 pid=1234 EVENT key=value key2="value with spaces"`
 *
 * One event is exactly one line: values are escaped (`\n`, `\r`, `\t`, `\"`, `\\`, `\uXXXX` for other control and
 * line-separator characters), quoted when they contain spaces / `=` / quotes / control characters or are empty, cut to
 * [MAX_VALUE_LEN] characters, and anything that looks like a URL is replaced by `<url>` (signed URLs carry tokens).
 */
object DiagFormat {
    const val MAX_VALUE_LEN = 200
    private val URL_REGEX = Regex("""(?i)[a-z][a-z0-9+.\-]*://[^\s"'<>]+""")

    fun timestamp(timeMs: Long, tz: TimeZone): String {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.ROOT)
        f.timeZone = tz
        val offsetMin = tz.getOffset(timeMs) / 60_000
        val sign = if (offsetMin < 0) '-' else '+'
        val abs = Math.abs(offsetMin)
        return f.format(java.util.Date(timeMs)) + sign + two(abs / 60) + ":" + two(abs % 60)
    }

    fun line(timeMs: Long, tz: TimeZone, pid: Int, event: String, fields: List<Pair<String, Any?>>): String {
        val sb = StringBuilder(96)
        sb.append(timestamp(timeMs, tz)).append(" pid=").append(pid).append(' ').append(token(event))
        for ((k, v) in fields) {
            if (v == null) continue
            sb.append(' ').append(token(k)).append('=').append(value(v.toString()))
        }
        return sb.toString()
    }

    /** Event and key names: letters, digits, `_`, `-`, `.` only. */
    fun token(s: String): String {
        if (s.isEmpty()) return "_"
        val ok = s.all { it.isLetterOrDigit() && it.code < 128 || it == '_' || it == '-' || it == '.' }
        if (ok) return s
        return s.map { if (it.isLetterOrDigit() && it.code < 128 || it == '_' || it == '-' || it == '.') it else '_' }.joinToString("")
    }

    fun value(raw: String): String {
        var s = if (raw.contains("://")) URL_REGEX.replace(raw, "<url>") else raw
        if (s.length > MAX_VALUE_LEN) {
            var end = MAX_VALUE_LEN
            if (Character.isHighSurrogate(s[end - 1])) end-- // do not split a surrogate pair
            s = s.substring(0, end) + "…"
        }
        if (s.isNotEmpty() && s.none(::needsQuote)) return s
        val sb = StringBuilder(s.length + 8).append('"')
        for (c in s) {
            when (c) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (isControl(c)) sb.append("\\u").append(String.format(Locale.ROOT, "%04x", c.code)) else sb.append(c)
            }
        }
        return sb.append('"').toString()
    }

    private fun needsQuote(c: Char) =
        c == ' ' || c == '=' || c == '"' || c == '\\' || isControl(c) || Character.isSpaceChar(c)

    private fun isControl(c: Char) =
        c.code < 0x20 || c.code == 0x7f || c == '\u0085' || c == ' ' || c == ' ' || Character.isISOControl(c)

    private fun two(n: Int) = if (n < 10) "0$n" else n.toString()
}
