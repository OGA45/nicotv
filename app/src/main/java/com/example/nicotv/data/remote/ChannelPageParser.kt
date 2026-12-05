package com.example.nicotv.data.remote

import com.example.nicotv.data.model.OwnerType
import com.example.nicotv.data.model.UploaderProfile
import com.example.nicotv.data.model.VideoSummary

/**
 * Parses https://ch.nicovideo.jp/{channel}/video list pages (server-rendered HTML; there is no guest JSON API for
 * channel listings, see NicoEndpoints.channelVideosUrl). Pure JVM, no Android classes, so it is unit-testable.
 * Everything is tolerant: a missing piece yields null/0 instead of an exception, an unrecognised page yields no items.
 */
object ChannelPageParser {

    class Result(val profile: UploaderProfile, val items: List<VideoSummary>)

    private val WATCH_ID = Regex("""/watch/([a-z]{2}\d+)""")
    private val IMG_SRC = Regex("""<img[^>]*\bsrc="([^"]+)"""")
    private val IMG_ALT = Regex("""<img[^>]*\balt="([^"]*)"""")
    private val DURATION = Regex("""data-style="videoLength">\s*([\d:]+)\s*<""")
    private val H3 = Regex("""<h3>(.*?)</h3>""", RegexOption.DOT_MATCHES_ALL)
    private val P = Regex("""<p>(.*?)</p>""", RegexOption.DOT_MATCHES_ALL)
    private val DD = Regex("""<dd>(.*?)</dd>""", RegexOption.DOT_MATCHES_ALL)
    private val DATE = Regex("""^(\d{4})/(\d{2})/(\d{2})\D*?(\d{1,2}):(\d{2})$""")
    private val TOTAL = Regex("""class="count">\s*<var>([\d,]+)</var>""")

    fun parse(html: String, channelId: String): Result {
        val total = TOTAL.find(html)?.groupValues?.get(1)?.let(::digits)?.toInt()
        val name = meta(html, "og:site_name") ?: channelId
        val profile = UploaderProfile(
            type = OwnerType.Channel,
            id = channelId,
            name = name,
            iconUrl = meta(html, "og:image"),
            description = meta(html, "og:description").orEmpty().trim(),
            videoCount = total,
        )
        val listStart = html.indexOf("c-videoList\"")
        val items = if (listStart < 0) emptyList() else {
            html.substring(listStart).split("class=\"watchLink\"").drop(1).mapNotNull { chunk ->
                parseItem(chunk.substringBefore("</a>"), channelId, name, profile.iconUrl)
            }
        }
        return Result(profile, items)
    }

    private fun parseItem(chunk: String, channelId: String, channelName: String, channelIcon: String?): VideoSummary? {
        val id = WATCH_ID.find(chunk)?.groupValues?.get(1) ?: return null
        val title = H3.find(chunk)?.groupValues?.get(1)?.let { unescape(it.trim()) }
            ?: IMG_ALT.find(chunk)?.groupValues?.get(1)?.let(::unescape).orEmpty()
        val counts = DD.findAll(chunk).map { digits(unescape(it.groupValues[1])) }.toList()
        // <p> #1 = description (may be absent), the last <p> = "2026/12/05(土) 00:00".
        val ps = P.findAll(chunk).map { unescape(it.groupValues[1].trim()) }.toList()
        val date = ps.lastOrNull()?.let(::isoDate)
        val desc = ps.firstOrNull()?.takeIf { ps.size > 1 }
        return VideoSummary(
            id = id,
            title = title,
            thumbnailUrl = IMG_SRC.find(chunk)?.groupValues?.get(1)?.let(::unescape),
            durationSec = DURATION.find(chunk)?.groupValues?.get(1)?.let(::seconds) ?: 0,
            viewCount = counts.getOrNull(0) ?: 0,
            commentCount = counts.getOrNull(1) ?: 0,
            mylistCount = counts.getOrNull(2) ?: 0,
            likeCount = 0,
            registeredAt = date,
            ownerId = channelId,
            ownerName = channelName,
            ownerIconUrl = channelIcon,
            shortDescription = desc,
            isPaymentRequired = chunk.contains("c-labelPaymentType") && chunk.contains("<strong>有料</strong>"),
        )
    }

    private fun meta(html: String, property: String): String? {
        val m = Regex("""<meta\s+property="${Regex.escape(property)}"\s+content="([^"]*)"""").find(html) ?: return null
        return unescape(m.groupValues[1]).takeIf { it.isNotBlank() }
    }

    private fun digits(s: String): Long = s.filter { it.isDigit() }.toLongOrNull() ?: 0

    /** "24:00" / "1:02:03" -> seconds. */
    private fun seconds(s: String): Int =
        s.split(':').mapNotNull { it.toIntOrNull() }.fold(0) { acc, v -> acc * 60 + v }

    /** "2026/12/05(土) 00:00" -> "2026-12-05T00:00:00+09:00" (the site shows JST). */
    private fun isoDate(s: String): String? {
        val m = DATE.find(s.trim()) ?: return null
        val (y, mo, d, h, mi) = m.destructured
        return "$y-$mo-${d}T${h.padStart(2, '0')}:$mi:00+09:00"
    }

    private val ENTITY = Regex("""&(#x[0-9a-fA-F]+|#\d+|amp|lt|gt|quot|apos|nbsp);""")

    fun unescape(s: String): String = ENTITY.replace(s) { m ->
        when (val e = m.groupValues[1]) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            "nbsp" -> " "
            else -> {
                val cp = if (e.startsWith("#x")) e.drop(2).toIntOrNull(16) else e.drop(1).toIntOrNull()
                if (cp != null && Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else m.value
            }
        }
    }
}
