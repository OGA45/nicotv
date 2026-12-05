package com.example.nicotv.data.remote.dto

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/** Shared Json config: tolerate schema drift. */
val NicoJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    explicitNulls = false
    encodeDefaults = true
}

/** niconico mixes numeric and string ids ("23721097" vs 4). Reads either as String. */
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
object FlexStringSerializer : KSerializer<String?> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("FlexString", PrimitiveKind.STRING)
    override fun deserialize(decoder: Decoder): String? {
        val el = (decoder as? JsonDecoder)?.decodeJsonElement() ?: return decoder.decodeString()
        return when {
            el is JsonNull -> null
            el is JsonPrimitive -> el.content
            else -> null
        }
    }

    override fun serialize(encoder: Encoder, value: String?) {
        if (value == null) encoder.encodeNull() else encoder.encodeString(value)
    }
}

@Serializable
data class MetaDto(
    val status: Int? = null,
    val errorCode: String? = null,
)

/** Used to read `{meta:{errorCode}, data:{reasonCode}}` error bodies. */
@Serializable
data class ErrorBodyDto(
    val meta: MetaDto? = null,
    val data: ErrorDataDto? = null,
)

@Serializable
data class ErrorDataDto(
    val reasonCode: String? = null,
)

@Serializable
data class CountDto(
    val view: Long? = null,
    val comment: Long? = null,
    val mylist: Long? = null,
    val like: Long? = null,
)

@Serializable
data class ThumbnailDto(
    val url: String? = null,
    val middleUrl: String? = null,
    val largeUrl: String? = null,
    val listingUrl: String? = null,
    val nHdUrl: String? = null,
    val player: String? = null,
)

/** Best thumbnail for ~16:9 cards, preferring the large/HD ones. */
fun ThumbnailDto?.best(): String? = this?.let { it.nHdUrl ?: it.largeUrl ?: it.listingUrl ?: it.middleUrl ?: it.player ?: it.url }
