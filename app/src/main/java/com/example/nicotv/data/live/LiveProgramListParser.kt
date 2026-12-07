package com.example.nicotv.data.live

import com.example.nicotv.data.remote.ChannelPageParser
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Program lists -> [LiveProgramSummary]. Pure JVM, tolerant: a wrong type or a missing key yields null / an empty
 * list, never an exception. A shape that is not recognised at all returns null from the `parse…` functions, so the
 * caller can tell 「読み込めなかった」 from 「0 件」.
 *
 * Verified with guests (docs/LIVE.md §5, 2026-12-06): ranking (HTML), recent, search. NOT verified with a login:
 * followed programs ([parseNotifyBox] / [parseFollow]) and timeshift reservations ([parseTimeshiftReservations]).
 */
object LiveProgramListParser {
    private const val RECENT_PAGE_SIZE = 70
    private const val SEARCH_PAGE_SIZE = 40
    private val EMBEDDED = Regex("""<script[^>]*\bid="embedded-data"[^>]*\bdata-props="([^"]*)"""")
    private val LV = Regex("""\b(lv\d{1,15})\b""")

    fun embeddedData(html: String): JsonObject? {
        val raw = EMBEDDED.find(html)?.groupValues?.get(1) ?: return null
        return (try { LiveJson.parseToJsonElement(ChannelPageParser.unescape(raw)) } catch (_: Exception) { null }) as? JsonObject
    }

    // ---- 人気: /ranking HTML (確認済み) ----

    /** `ranking.officialAndChannelPrograms` then `ranking.userPrograms`, each `{type:"seed", value:{…}}`. Null: no `ranking` key. */
    fun parseRanking(html: String): List<LiveProgramSummary>? {
        val ranking = embeddedData(html)?.obj("ranking") ?: return null
        val seeds = listOf("officialAndChannelPrograms", "userPrograms").flatMap { k ->
            ranking.arr(k)?.mapNotNull { (it as? JsonObject)?.let { e -> e.obj("value") ?: e } } ?: emptyList()
        }
        if (ranking.arr("officialAndChannelPrograms") == null && ranking.arr("userPrograms") == null) return null
        return seeds.mapNotNull(::fromProgramObject).distinctBy { it.id }
    }

    // ---- カテゴリ: recent API (確認済み) ----

    /**
     * `{meta:{totalCount}, data:[…]}`. 70 per request; `offset` is a 0-based PAGE index ([pageIndex]), not an item
     * offset (確認済み 2026-12-06: offset=1 is the second block of 70, offset=70 is empty). Null: no `data` array.
     */
    fun parseRecent(body: String, pageIndex: Int): LiveProgramPage? {
        val root = rootObject(body) ?: return null
        val data = root.arr("data") ?: return null
        val items = data.mapNotNull { (it as? JsonObject)?.let(::fromProgramObject) }
        val total = root.obj("meta")?.long("totalCount")
        val hasNext = if (total != null) (pageIndex + 1).toLong() * RECENT_PAGE_SIZE < total && data.isNotEmpty() else data.size >= RECENT_PAGE_SIZE
        return LiveProgramPage(items, hasNext)
    }

    // ---- 検索 (確認済み) ----

    /** `{meta, data:{totalCount, programs:[…]}}`, 40 per page. Null: no `data.programs` array. */
    fun parseSearch(body: String, page: Int): LiveProgramPage? {
        val data = rootObject(body)?.obj("data") ?: return null
        val programs = data.arr("programs") ?: return null
        val items = programs.mapNotNull { (it as? JsonObject)?.let(::fromProgramObject) }
        val total = data.long("totalCount")
        val hasNext = if (total != null) page.toLong() * SEARCH_PAGE_SIZE < total && programs.isNotEmpty() else programs.size >= SEARCH_PAGE_SIZE
        return LiveProgramPage(items, hasNext)
    }

    /** Search answers 400 `PAGE_LIMIT_EXCEEDED` past the last allowed page: that is the end of the list, not an error. */
    fun isPageLimit(body: String): Boolean =
        rootObject(body)?.obj("meta")?.str("errorCode") == "PAGE_LIMIT_EXCEEDED"

    // ---- フォロー中 (未確認 with a login) ----

    /**
     * `papi.live.nicovideo.jp/api/relive/notifybox.content.php?page=1&rows=100`, the call behind the official page's
     * follow-notification panel (field names read from the official JS and NiconicoToolkit):
     * `data.notifybox_content[{id, title, thumbnail_url, thumbnail_link_url, community_name, elapsed_time, …}]`,
     * `data.total_page`. Null: no `notifybox_content` array.
     */
    fun parseNotifyBox(body: String, page: Int, nowMs: Long): LiveProgramPage? {
        val data = rootObject(body)?.obj("data") ?: return null
        val list = data.arr("notifybox_content") ?: return null
        val items = list.mapNotNull { (it as? JsonObject)?.let { o -> fromNotifyBox(o, nowMs) } }
        val totalPage = data.long("total_page")
        return LiveProgramPage(items, hasNext = totalPage != null && page < totalPage && list.isNotEmpty())
    }

    private fun fromNotifyBox(o: JsonObject, nowMs: Long): LiveProgramSummary? {
        val rawId = o.anyString("id")?.trim()
        // A bare number (no `lv`) is taken as the program number; the link is the better source when it has the id.
        val id = programId(rawId, o.anyString("thumbnail_link_url"))
            ?: rawId?.takeIf { it.length in 1..15 && it.all(Char::isDigit) }?.let { "lv$it" }
            ?: return null
        val elapsed = o.long("elapsed_time")
        return LiveProgramSummary(
            id = id,
            title = o.str("title").orEmpty().ifBlank { id },
            thumbnailUrl = o.str("thumbnail_url")?.takeIf { it.startsWith("http") },
            providerName = o.str("community_name")?.takeIf { it.isNotBlank() },
            // The official panel shows Math.abs(elapsed_time): a negative value presumably means not started yet.
            state = if (elapsed != null && elapsed < 0) LiveProgramState.SCHEDULED else LiveProgramState.ON_AIR,
            beginMs = elapsed?.let { nowMs - it * 1000 },
            watchCount = null,
            commentCount = null,
            elapsedSec = elapsed?.takeIf { it >= 0 },
        )
    }

    /**
     * `live.nicovideo.jp/front/api/pages/follow/v1/programs` (exists; the answer shape is unknown, a guest gets 401).
     * Falls back on "the first array of objects under `data`" (`data`, `data.programs`, `data.items`, …), each element
     * read like a recent / search item. Null: no such array.
     */
    fun parseFollow(body: String): LiveProgramPage? {
        val data = rootObject(body)?.get("data") ?: return null
        val list = firstObjectArray(data, depth = 0) ?: return null
        return LiveProgramPage(list.mapNotNull { (it as? JsonObject)?.let(::fromProgramObject) }, hasNext = false)
    }

    private fun firstObjectArray(e: JsonElement, depth: Int): JsonArray? = when {
        e is JsonArray -> e.takeIf { a -> a.isEmpty() || a.any { it is JsonObject } }
        e is JsonObject && depth < 2 -> {
            val preferred = listOf("programs", "items", "list", "contents", "programList")
            (preferred.mapNotNull { e[it] } + e.values).firstNotNullOfOrNull { firstObjectArray(it, depth + 1) }
        }
        else -> null
    }

    // ---- タイムシフト予約 (確認済み: guest gets an empty list; 未確認 with a login) ----

    /**
     * `live.nicovideo.jp/embed/timeshift-reservations` HTML: `embedded-data.reservations.reservations[]`. An element
     * is read as NiconicoToolkit's `TimeshiftReservationsResponse` describes it (`program{title, schedule{…}}`,
     * `programProvider{name}`, `thumbnail`, `timeshiftSetting{status, endTime, …}`, `timeshiftTicket{expireTime}`),
     * with several fallbacks. Null: no `reservations.reservations` array.
     */
    fun parseTimeshiftReservations(html: String, nowMs: Long): List<LiveProgramSummary>? {
        val list = embeddedData(html)?.obj("reservations")?.arr("reservations") ?: return null
        return list.mapNotNull { (it as? JsonObject)?.let { o -> fromReservation(o, nowMs) } }.distinctBy { it.id }
    }

    private fun fromReservation(o: JsonObject, nowMs: Long): LiveProgramSummary? {
        val program = o.obj("program")
        val id = programId(
            o.anyString("id"), o.anyString("nicoliveProgramId"),
            program?.anyString("nicoliveProgramId"), program?.anyString("id"),
            program?.anyString("watchPageUrl"), o.anyString("watchPageUrl"),
        ) ?: return null
        val schedule = program?.obj("schedule")
        val begin = timeMs(schedule?.get("beginTime")) ?: timeMs(schedule?.get("openTime")) ?: timeMs(program?.get("beginTime"))
        val setting = o.obj("timeshiftSetting")
        val ticket = o.obj("timeshiftTicket")
        val provider = o.obj("programProvider") ?: program?.obj("supplier") ?: program?.obj("provider")
        val state = when (schedule?.str("status")?.uppercase()) {
            "ON_AIR" -> LiveProgramState.ON_AIR
            "ENDED" -> LiveProgramState.ENDED
            "RELEASED", "BEFORE_RELEASE", "BEFORE" -> LiveProgramState.SCHEDULED
            else -> if (begin != null && begin > nowMs) LiveProgramState.SCHEDULED else LiveProgramState.ENDED
        }
        val stats = o.obj("statistics") ?: program?.obj("statistics")
        return LiveProgramSummary(
            id = id,
            title = (program?.str("title") ?: o.str("title")).orEmpty().ifBlank { id },
            thumbnailUrl = reservationThumbnail(o, program),
            providerName = provider?.str("name")?.takeIf { it.isNotBlank() },
            state = state,
            beginMs = begin,
            watchCount = stats?.long("watchCount"),
            commentCount = stats?.long("commentCount"),
            note = reservationNote(setting, ticket, o, nowMs),
        )
    }

    /**
     * The real item shape is not documented, so: the known fields first (`thumbnail`, `program.thumbnail`,
     * `listingThumbnail`, `thumbnailUrl`, …), then any URL anywhere in the item whose key path looks like a
     * thumbnail / screenshot / image (never an icon or avatar). Protocol-relative URLs get `https:`.
     */
    internal fun reservationThumbnail(o: JsonObject, program: JsonObject?): String? {
        val known = listOf(
            o["thumbnail"], program?.get("thumbnail"), o["thumbnailUrl"], program?.get("thumbnailUrl"),
            program?.get("listingThumbnail"), o["listingThumbnail"], o["thumbnails"], program?.get("thumbnails"),
        )
        known.firstNotNullOfOrNull { firstHttpString(it) }?.let { return it }
        val found = ArrayList<Pair<String, String>>()
        collectUrls(o, "", 0, found)
        val looksLikeImage = Regex("thumb|screenshot|image|picture|poster", RegexOption.IGNORE_CASE)
        val notAnImage = Regex("icon|avatar|user|logo|banner", RegexOption.IGNORE_CASE)
        return found.firstOrNull { (path, _) -> looksLikeImage.containsMatchIn(path) && !notAnImage.containsMatchIn(path) }?.second
    }

    private fun collectUrls(e: JsonElement?, path: String, depth: Int, out: MutableList<Pair<String, String>>) {
        if (depth > 5) return
        when (e) {
            is JsonPrimitive -> if (e.isString) normalizeUrl(e.content)?.let { out += path to it }
            is JsonObject -> e.forEach { (k, v) -> collectUrls(v, "$path/$k", depth + 1, out) }
            is JsonArray -> e.forEachIndexed { i, v -> collectUrls(v, "$path/$i", depth + 1, out) }
            else -> {}
        }
    }

    private fun normalizeUrl(s: String): String? = when {
        s.startsWith("https://") || s.startsWith("http://") -> s
        s.startsWith("//") -> "https:$s"
        else -> null
    }

    /**
     * Key structure only (no values, depth <= [maxDepth]) of the first element of a reservations list, e.g.
     * `id,program{title,schedule{…}},thumbnail{huge{…}}`. For the `NicoLive` log, to learn the real shape on a device.
     */
    fun reservationKeyTree(html: String, maxDepth: Int = 3): String? {
        val first = embeddedData(html)?.obj("reservations")?.arr("reservations")?.firstOrNull() as? JsonObject ?: return null
        return keyTree(first, 1, maxDepth)
    }

    private fun keyTree(o: JsonObject, depth: Int, maxDepth: Int): String = o.entries.joinToString(",") { (k, v) ->
        val inner = when {
            v is JsonObject && depth < maxDepth -> "{" + keyTree(v, depth + 1, maxDepth) + "}"
            v is JsonObject -> "{…}"
            v is JsonArray -> (v.firstOrNull() as? JsonObject)?.let { if (depth < maxDepth) "[{" + keyTree(it, depth + 1, maxDepth) + "}]" else "[{…}]" } ?: "[]"
            else -> ""
        }
        k + inner
    }

    /** "視聴可 ・ 12月10日(木) 23:59 まで" / "公開前" / "視聴期限切れ" / "予約済み"; null when the data says nothing. */
    internal fun reservationNote(setting: JsonObject?, ticket: JsonObject?, root: JsonObject, nowMs: Long): String? {
        val expire = timeMs(ticket?.get("expireTime")) ?: timeMs(setting?.get("endTime"))
        val parts = ArrayList<String>(2)
        val expired = expire != null && expire <= nowMs
        when {
            root.bool("isActive") == false || setting?.str("status")?.uppercase() == "ENDED" || expired -> parts += "視聴期限切れ"
            setting?.str("status")?.uppercase() == "OPENED" -> parts += "視聴可"
            setting?.str("status")?.uppercase() == "CLOSED" -> parts += "公開前"
            ticket != null -> parts += "予約済み"
        }
        if (expire != null && !expired) parts += "${LiveTime.formatJst(expire)} まで"
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" ・ ")
    }

    // ---- shared mapping ----

    private fun rootObject(body: String): JsonObject? =
        try { LiveJson.parseToJsonElement(body) as? JsonObject } catch (_: Exception) { null }

    /**
     * ranking seed value / recent item / search item. Keys differ: id = `nicoliveProgramId` | `id`; status =
     * `status` | `liveCycle`; times = `beginTime` (s) | `beginAt` (ms); provider = `supplier` | `programProvider` |
     * `socialGroup`; pay flag = `payment` | `isPayProgram`.
     */
    internal fun fromProgramObject(o: JsonObject): LiveProgramSummary? {
        val id = programId(o.anyString("nicoliveProgramId"), o.anyString("id"), o.anyString("watchPageUrl")) ?: return null
        val provider = o.obj("supplier") ?: o.obj("programProvider")
        // Channel / official programs: the channel name beats the generic supplier ("株式会社ドワンゴ").
        val providerName = o.obj("socialGroup")?.str("name")?.takeIf { it.isNotBlank() }
            ?: provider?.str("name")?.takeIf { it.isNotBlank() }
        val begin = timeMs(o["beginTime"]) ?: timeMs(o["beginAt"]) ?: timeMs(o["openTime"]) ?: timeMs(o["openAt"])
        val state = when ((o.str("status") ?: o.str("liveCycle"))?.uppercase()) {
            "ON_AIR" -> LiveProgramState.ON_AIR
            "ENDED" -> LiveProgramState.ENDED
            "RELEASED", "BEFORE_RELEASE", "BEFORE" -> LiveProgramState.SCHEDULED
            else -> LiveProgramState.UNKNOWN
        }
        val stats = o.obj("statistics")
        return LiveProgramSummary(
            id = id,
            title = o.str("title").orEmpty().ifBlank { id },
            thumbnailUrl = (o.str("listingThumbnail") ?: o.str("flippedListingThumbnail") ?: o.str("thumbnailUrl"))
                ?.takeIf { it.startsWith("http") },
            providerName = providerName,
            state = state,
            beginMs = begin,
            watchCount = stats?.long("watchCount"),
            commentCount = stats?.long("commentCount"),
        )
    }

    /** The first value that holds an `lv…` id (bare, or inside a URL). */
    internal fun programId(vararg candidates: String?): String? {
        for (c in candidates) {
            val s = c?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            LV.find(s)?.let { return it.groupValues[1] }
        }
        return null
    }

    /** Epoch seconds, epoch milliseconds (> 1e11) or an ISO-8601 string -> epoch ms. */
    internal fun timeMs(e: JsonElement?): Long? {
        val p = e as? JsonPrimitive ?: return null
        val n = p.content.toDoubleOrNull()?.toLong() ?: return LiveTime.parseIso(p.content)
        return when {
            n <= 0 -> null
            n > 100_000_000_000L -> n
            else -> n * 1000
        }
    }

    private fun JsonObject.anyString(k: String): String? = (this[k] as? JsonPrimitive)?.content

    /** First `http…` string in [e] (a string, or any nesting of objects / arrays). */
    private fun firstHttpString(e: JsonElement?, depth: Int = 0): String? = when {
        e is JsonPrimitive -> if (e.isString) normalizeUrl(e.content) else null
        e is JsonObject && depth < 3 -> e.values.firstNotNullOfOrNull { firstHttpString(it, depth + 1) }
        e is JsonArray && depth < 3 -> e.firstNotNullOfOrNull { firstHttpString(it, depth + 1) }
        else -> null
    }
}
