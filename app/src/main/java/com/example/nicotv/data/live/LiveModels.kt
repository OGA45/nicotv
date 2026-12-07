package com.example.nicotv.data.live

import java.io.IOException

/** Any failure of the live data layer. [message] is short Japanese, safe to show. */
class LiveException(message: String, cause: Throwable? = null) : IOException(message, cause)

enum class LiveStatus { BEFORE, ON_AIR, ENDED, UNKNOWN }

/** `programTimeshift` + the user's timeshift state from the watch page. */
data class LiveTimeshift(
    /** `publication.status`: Before | Open | … (only these two were seen). */
    val publicationStatus: String?,
    /** `publication.expireTime` in ms, null = no limit. */
    val expireAtMs: Long?,
    /** `reservation.expireTime` in ms (reservation deadline). */
    val reservationDeadlineMs: Long?,
    /** `watchLimit`, e.g. "Unlimited" / "Once" (未確認 values besides Unlimited). */
    val watchLimit: String?,
    val needReservation: Boolean,
    val isReserved: Boolean,
    /** `userProgramTimeshiftWatch.status` (null, "NoPermission", …). */
    val userStatus: String?,
)

/** Everything the player needs from the watch page `embedded-data`. Every field is optional upstream. */
data class LiveWatchInfo(
    val programId: String,
    val title: String,
    val providerName: String?,
    /** community | channel | official */
    val providerType: String?,
    val status: LiveStatus,
    val openTimeMs: Long?,
    val beginTimeMs: Long?,
    val endTimeMs: Long?,
    /** Comment `vpos = 0` (epoch ms). Falls back to openTime / beginTime. */
    val vposBaseTimeMs: Long?,
    /** `site.relive.webSocketUrl`; null when the viewer may not watch. */
    val webSocketUrl: String?,
    val isLoggedIn: Boolean,
    val canWatch: Boolean?,
    val needLogin: Boolean,
    /** `programWatch.condition.payment` == "Ticket" (or any other non-empty value). */
    val isPaid: Boolean,
    val hasTicket: Boolean,
    val isFollowerOnly: Boolean,
    val isPayChannel: Boolean,
    val isChannelMember: Boolean,
    val isCountryRestricted: Boolean,
    val timeshift: LiveTimeshift?,
    val maxQuality: String?,
    /** premiumHigh | allHigh | single */
    val streamAllocationType: String?,
) {
    /** True for a timeshift (ended program) session. */
    val isTimeshift: Boolean get() = status == LiveStatus.ENDED || webSocketUrl?.contains("/timeshift") == true

    fun availability(nowMs: Long): LiveAvailability = LiveAvailability.of(this, nowMs)
}

/** Can the program be played now, and if not, why (Japanese message for the pre-play screen). */
sealed class LiveAvailability(val message: String) {
    data object Playable : LiveAvailability("")
    class NotStarted(val beginTimeMs: Long?) : LiveAvailability(
        "放送開始前です" + (beginTimeMs?.let { "（${LiveTime.formatJst(it)} 開始予定）" } ?: ""),
    )
    data object NoTimeshift : LiveAvailability("この番組は終了しました。タイムシフトはありません（または公開が終了しました）")
    data object TimeshiftNotPublished : LiveAvailability("タイムシフトは公開前です。放送終了後、公開されるまでお待ちください")
    class TimeshiftExpired(val expireAtMs: Long) : LiveAvailability(
        "タイムシフトの公開期間が終了しました（${LiveTime.formatJst(expireAtMs)} まで）",
    )
    /** Guests cannot reserve: [canReserve] is false and the message asks them to log in. */
    class NeedsReservation(val canReserve: Boolean) : LiveAvailability(
        if (canReserve) "このタイムシフトを視聴するには予約が必要です"
        else "このタイムシフトを視聴するには予約が必要です（ログインして予約してください）",
    )
    /** Reserved but the viewing right is not used yet: offer 「視聴を開始する」 (PATCH). */
    class ReservedNotStarted(val watchLimit: String?) : LiveAvailability(
        "タイムシフト予約済みです。視聴を開始すると視聴期限が始まります" +
            if (watchLimit != null && watchLimit != "Unlimited") "（この番組は視聴回数に制限があります）" else "",
    )
    data object Paid : LiveAvailability("有料番組のため視聴できません（チケットが必要です）")
    data object MemberOnly : LiveAvailability("チャンネル会員限定の番組です")
    data object FollowerOnly : LiveAvailability("フォロワー限定の番組です")
    data object LoginRequired : LiveAvailability("この番組の視聴にはログインが必要です（設定からログインしてください）")
    data object RegionRestricted : LiveAvailability("この番組は日本国内でのみ視聴できます")
    class Unavailable(timeshift: Boolean) : LiveAvailability(
        if (timeshift) "このタイムシフトは視聴できません" else "この番組は視聴できません",
    )

    companion object {
        /**
         * Decision order (docs/LIVE.md §6.2 / §7): a non-empty webSocketUrl always wins; otherwise the most specific
         * reason we can read from the page.
         */
        fun of(i: LiveWatchInfo, nowMs: Long): LiveAvailability {
            if (!i.webSocketUrl.isNullOrBlank()) return Playable
            val loginRequired = i.needLogin && !i.isLoggedIn
            val paid = i.isPaid && !i.hasTicket
            val memberOnly = i.isPayChannel && !i.isChannelMember && i.canWatch == false
            return when (i.status) {
                LiveStatus.BEFORE -> NotStarted(i.beginTimeMs ?: i.openTimeMs)
                LiveStatus.ON_AIR, LiveStatus.UNKNOWN -> when {
                    loginRequired -> LoginRequired
                    paid -> Paid
                    i.isFollowerOnly -> FollowerOnly
                    memberOnly -> MemberOnly
                    i.isCountryRestricted -> RegionRestricted
                    else -> Unavailable(timeshift = false)
                }
                LiveStatus.ENDED -> {
                    val ts = i.timeshift ?: return NoTimeshift
                    when {
                        ts.publicationStatus.equals("Before", ignoreCase = true) -> TimeshiftNotPublished
                        ts.expireAtMs != null && ts.expireAtMs <= nowMs -> TimeshiftExpired(ts.expireAtMs)
                        loginRequired -> LoginRequired
                        paid -> Paid
                        ts.needReservation && ts.isReserved -> ReservedNotStarted(ts.watchLimit)
                        ts.needReservation -> NeedsReservation(canReserve = i.isLoggedIn)
                        i.isFollowerOnly -> FollowerOnly
                        memberOnly -> MemberOnly
                        i.isCountryRestricted -> RegionRestricted
                        else -> Unavailable(timeshift = true)
                    }
                }
            }
        }
    }
}

/** Live stream qualities (`stream.availableQualities`): labels and ordering. */
object LiveQualities {
    const val ABR = "abr"

    /** Requested first; the server substitutes the nearest available one (確認済み) and we then pick the best. */
    const val INITIAL = "super_high"

    private val NEW_STYLE = Regex("""^([0-9.]+)(M|k)bps(\d+)p(\d+)fps$""")

    /** Higher = better picture. abr is not ranked (-1); audio-only ranks below every video quality. */
    fun rank(q: String): Int {
        NEW_STYLE.matchEntire(q)?.let { m ->
            val height = m.groupValues[3].toIntOrNull() ?: 0
            val fps = m.groupValues[4].toIntOrNull() ?: 0
            return height * 100 + fps
        }
        return when (q) {
            "super_high" -> 720_25 // 720p 3Mbps (seen on user programs)
            "high" -> 720_20
            "normal" -> 450_30
            "low" -> 288_20
            "super_low" -> 288_10
            "audio_high" -> 2
            "audio_only" -> 1
            ABR -> -1
            else -> 0
        }
    }

    fun isAudioOnly(q: String) = q.startsWith("audio")

    /** Highest video quality on offer (the app default, like videos), else abr / the first entry. */
    fun best(available: List<String>): String? =
        available.filter { it != ABR && !isAudioOnly(it) && rank(it) > 0 }.maxByOrNull(::rank)
            ?: available.firstOrNull { it == ABR } ?: available.firstOrNull()

    fun label(q: String): String {
        NEW_STYLE.matchEntire(q)?.let { m ->
            val unit = if (m.groupValues[2] == "M") "Mbps" else "kbps"
            return "${m.groupValues[3]}p${m.groupValues[4]}（${m.groupValues[1]}$unit）"
        }
        return when (q) {
            ABR -> "自動"
            "super_high" -> "超高画質"
            "high" -> "高画質"
            "normal" -> "標準画質"
            "low" -> "低画質"
            "super_low" -> "超低画質"
            "audio_high" -> "音声のみ（高音質）"
            "audio_only" -> "音声のみ"
            else -> q
        }
    }
}

/** Minimal ISO-8601 parsing and JST formatting without java.time (minSdk 24 has no desugaring here). */
object LiveTime {
    private val ISO = Regex("""^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})(?:\.(\d{1,9}))?(Z|[+-]\d{2}:?\d{2})?$""")
    private const val JST_OFFSET_MS = 9 * 3600_000L
    private val WEEKDAYS = arrayOf("日", "月", "火", "水", "木", "金", "土")

    /** "2026-12-06T10:00:00+09:00" / "…T02:41:45.000Z" -> epoch ms. Without an offset, JST is assumed. */
    fun parseIso(s: String?): Long? {
        val m = ISO.matchEntire(s?.trim() ?: return null) ?: return null
        val g = m.groupValues
        val days = daysFromCivil(g[1].toInt(), g[2].toInt(), g[3].toInt())
        val frac = g[7].takeIf { it.isNotEmpty() }?.padEnd(3, '0')?.take(3)?.toInt() ?: 0
        val local = ((days * 24 + g[4].toInt()) * 60 + g[5].toInt()) * 60_000L + g[6].toInt() * 1000L + frac
        val offsetMs = when (val z = g[8]) {
            "" -> JST_OFFSET_MS
            "Z" -> 0L
            else -> {
                val digits = z.substring(1).replace(":", "")
                val ms = (digits.substring(0, 2).toInt() * 60 + digits.substring(2, 4).toInt()) * 60_000L
                if (z[0] == '-') -ms else ms
            }
        }
        return local - offsetMs
    }

    /** "12月6日(土) 10:00" in JST. */
    fun formatJst(epochMs: Long): String {
        val local = epochMs + JST_OFFSET_MS
        val days = Math.floorDiv(local, 86_400_000L)
        val msOfDay = Math.floorMod(local, 86_400_000L)
        val (_, month, day) = civilFromDays(days)
        val wd = WEEKDAYS[Math.floorMod(days + 4, 7L).toInt()] // 1970-01-01 was a Thursday
        val h = msOfDay / 3_600_000L
        val mi = (msOfDay / 60_000L) % 60
        return "${month}月${day}日($wd) %d:%02d".format(h, mi)
    }

    /** Howard Hinnant's days_from_civil. */
    internal fun daysFromCivil(y0: Int, m: Int, d: Int): Long {
        val y = if (m <= 2) y0 - 1 else y0
        val era = Math.floorDiv(y, 400)
        val yoe = y - era * 400
        val mp = (m + 9) % 12
        val doy = (153 * mp + 2) / 5 + d - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146_097L + doe - 719_468L
    }

    private fun civilFromDays(z0: Long): Triple<Int, Int, Int> {
        val z = z0 + 719_468L
        val era = Math.floorDiv(z, 146_097L)
        val doe = z - era * 146_097L
        val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = (doy - (153 * mp + 2) / 5 + 1).toInt()
        val m = (if (mp < 10) mp + 3 else mp - 9).toInt()
        val y = (yoe + era * 400 + if (m <= 2) 1 else 0).toInt()
        return Triple(y, m, d)
    }
}
