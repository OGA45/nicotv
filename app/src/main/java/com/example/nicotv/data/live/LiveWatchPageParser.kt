package com.example.nicotv.data.live

import com.example.nicotv.data.remote.ChannelPageParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

internal val LiveJson = Json { ignoreUnknownKeys = true; isLenient = true }

/** Defensive JSON accessors: wrong types and nulls read as null. */
internal fun JsonObject.obj(k: String): JsonObject? = this[k] as? JsonObject
internal fun JsonObject.arr(k: String): JsonArray? = this[k] as? JsonArray
internal fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
internal fun JsonObject.long(k: String): Long? =
    (this[k] as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() ?: it.contentOrNull?.toLongOrNull() }
internal fun JsonObject.bool(k: String): Boolean? = (this[k] as? JsonPrimitive)?.let { it.booleanOrNull }
internal fun JsonElement.strOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull

/**
 * live.nicovideo.jp/watch/{id} HTML -> [LiveWatchInfo]. Only `embedded-data` is read (docs/LIVE.md §1.1). Pure, so the
 * mapping and every permission state are unit-tested with a sanitized fixture.
 */
object LiveWatchPageParser {
    private val EMBEDDED = Regex("""<script[^>]*\bid="embedded-data"[^>]*\bdata-props="([^"]*)"""")

    fun extractEmbeddedJson(html: String): JsonObject {
        val raw = EMBEDDED.find(html)?.groupValues?.get(1)
            ?: throw LiveException("番組ページの形式が想定と異なります（embedded-data がありません）")
        return try {
            LiveJson.parseToJsonElement(ChannelPageParser.unescape(raw)) as? JsonObject
        } catch (e: Exception) {
            null
        } ?: throw LiveException("番組ページの形式が想定と異なります")
    }

    fun parse(html: String, fallbackProgramId: String): LiveWatchInfo =
        fromEmbedded(extractEmbeddedJson(html), fallbackProgramId)

    fun fromEmbedded(root: JsonObject, fallbackProgramId: String): LiveWatchInfo {
        val program = root.obj("program") ?: JsonObject(emptyMap())
        fun sec(k: String) = program.long(k)?.takeIf { it > 0 }?.let { it * 1000 }
        val status = when (program.str("status")?.uppercase()) {
            "ON_AIR" -> LiveStatus.ON_AIR
            "ENDED" -> LiveStatus.ENDED
            "RELEASED", "BEFORE_RELEASE", "BEFORE" -> LiveStatus.BEFORE
            else -> LiveStatus.UNKNOWN
        }
        val social = root.obj("socialGroup")
        val userWatch = root.obj("userProgramWatch")
        val watchCondition = root.obj("programWatch")?.obj("condition")
        val payment = watchCondition?.str("payment")
        val tsObj = root.obj("programTimeshift")
        val timeshift = tsObj?.let { ts ->
            LiveTimeshift(
                publicationStatus = ts.obj("publication")?.str("status"),
                expireAtMs = ts.obj("publication")?.long("expireTime")?.takeIf { it > 0 }?.let { it * 1000 },
                reservationDeadlineMs = ts.obj("reservation")?.long("expireTime")?.takeIf { it > 0 }?.let { it * 1000 },
                watchLimit = ts.str("watchLimit"),
                needReservation = root.obj("programTimeshiftWatch")?.obj("condition")?.bool("needReservation") == true,
                isReserved = root.obj("userProgramReservation")?.bool("isReserved") == true,
                userStatus = root.obj("userProgramTimeshiftWatch")?.str("status"),
            )
        }
        val openMs = sec("openTime")
        val beginMs = sec("beginTime")
        return LiveWatchInfo(
            programId = program.str("nicoliveProgramId")?.takeIf { it.isNotBlank() } ?: fallbackProgramId,
            title = program.str("title")?.takeIf { it.isNotBlank() } ?: fallbackProgramId,
            providerName = program.obj("supplier")?.str("name")?.takeIf { it.isNotBlank() }
                ?: social?.str("name")?.takeIf { it.isNotBlank() },
            providerType = program.str("providerType"),
            status = status,
            openTimeMs = openMs,
            beginTimeMs = beginMs,
            endTimeMs = sec("endTime") ?: sec("scheduledEndTime"),
            vposBaseTimeMs = sec("vposBaseTime") ?: openMs ?: beginMs,
            webSocketUrl = root.obj("site")?.obj("relive")?.str("webSocketUrl")?.takeIf { it.isNotBlank() },
            isLoggedIn = root.obj("user")?.bool("isLoggedIn") == true,
            canWatch = userWatch?.bool("canWatch"),
            needLogin = watchCondition?.bool("needLogin") == true,
            isPaid = !payment.isNullOrBlank(),
            hasTicket = userWatch?.obj("payment")?.bool("hasTicket") == true,
            isFollowerOnly = program.bool("isFollowerOnly") == true,
            isPayChannel = social?.bool("isPayChannel") == true,
            isChannelMember = social?.bool("isJoined") == true,
            isCountryRestricted = userWatch?.bool("isCountryRestrictionTarget") == true,
            timeshift = timeshift,
            maxQuality = program.obj("stream")?.str("maxQuality"),
            streamAllocationType = root.obj("player")?.str("streamAllocationType"),
        )
    }
}
