package app.homebroadcast.cast

import app.homebroadcast.data.Volume
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

object NS {
    const val CONNECTION = "urn:x-cast:com.google.cast.tp.connection"
    const val HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
    const val RECEIVER = "urn:x-cast:com.google.cast.receiver"
    const val MEDIA = "urn:x-cast:com.google.cast.media"
}

const val DEFAULT_MEDIA_RECEIVER_APP_ID = "CC1AD845"
const val RECEIVER_ID = "receiver-0"
const val SENDER_ID = "sender-0"

data class CastApp(
    val appId: String,
    val sessionId: String,
    val transportId: String,
    val displayName: String,
)

data class MediaState(
    val playerState: String,
    val idleReason: String?,
    val currentTimeSec: Double?,
    val durationMs: Long?,
)

data class MediaStatus(val states: List<MediaState>)

/** JSON helpers (kotlinx.serialization so they are unit-testable on the JVM). */
internal fun JsonObject.string(key: String): String? {
    val e = this[key]
    return if (e is JsonPrimitive && e !is JsonNull) e.content else null
}

internal fun JsonObject.number(key: String): Double? {
    val e = this[key]
    return if (e is JsonPrimitive && e !is JsonNull) e.content.toDoubleOrNull() else null
}

internal fun JsonObject.bool(key: String): Boolean? {
    val e = this[key]
    return if (e is JsonPrimitive && e !is JsonNull) e.content.toBooleanStrictOrNull() else null
}

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray

object CastJson {
    private val json = Json { ignoreUnknownKeys = true }

    fun parseObject(text: String): JsonObject? = try {
        json.parseToJsonElement(text) as? JsonObject
    } catch (_: Exception) {
        null
    }

    /** Receiver volume + mute flag from a RECEIVER_STATUS payload. */
    fun parseVolume(receiverStatus: JsonObject): Volume? {
        val status = receiverStatus.obj("status") ?: return null
        val vol = status.obj("volume") ?: return null
        val level = vol.number("level") ?: return null
        return Volume(level.toFloat().coerceIn(0f, 1f), vol.bool("muted") ?: false)
    }

    /** The running application entry with the given appId, if any. */
    fun parseApp(receiverStatus: JsonObject, appId: String = DEFAULT_MEDIA_RECEIVER_APP_ID): CastApp? {
        val apps = receiverStatus.obj("status")?.arr("applications") ?: return null
        val app = apps.mapNotNull { it as? JsonObject }.firstOrNull { it.string("appId") == appId } ?: return null
        val sessionId = app.string("sessionId") ?: return null
        val transportId = app.string("transportId") ?: sessionId
        return CastApp(
            appId = appId,
            sessionId = sessionId,
            transportId = transportId,
            displayName = app.string("displayName") ?: "Receiver",
        )
    }

    /** Parses a MEDIA_STATUS payload; returns null if it is not a MEDIA_STATUS message. */
    fun parseMediaStatus(mediaStatus: JsonObject): MediaStatus? {
        if (mediaStatus.string("type") != "MEDIA_STATUS") return null
        val arr = mediaStatus.arr("status") ?: return MediaStatus(emptyList())
        val states = arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val state = o.string("playerState") ?: return@mapNotNull null
            val duration = o.obj("media")?.number("duration")?.let { (it * 1000.0).toLong() }
            MediaState(
                playerState = state,
                idleReason = o.string("idleReason"),
                currentTimeSec = o.number("currentTime"),
                durationMs = duration,
            )
        }
        return MediaStatus(states)
    }

    // Payload builders -------------------------------------------------------

    fun connectPayload(): JsonObject = buildJsonObject {
        put("type", "CONNECT")
        putJsonObject("origin") {}
    }

    fun closePayload(): JsonObject = buildJsonObject { put("type", "CLOSE") }

    fun getStatusPayload(): JsonObject = buildJsonObject { put("type", "GET_STATUS") }

    fun setVolumePayload(level: Float, muted: Boolean): JsonObject = buildJsonObject {
        put("type", "SET_VOLUME")
        putJsonObject("volume") {
            put("level", level.coerceIn(0f, 1f))
            put("muted", muted)
        }
    }

    fun launchPayload(appId: String = DEFAULT_MEDIA_RECEIVER_APP_ID): JsonObject = buildJsonObject {
        put("type", "LAUNCH")
        put("appId", appId)
    }

    fun stopPayload(sessionId: String): JsonObject = buildJsonObject {
        put("type", "STOP")
        put("sessionId", sessionId)
    }

    fun loadPayload(url: String, contentType: String, title: String): JsonObject = buildJsonObject {
        put("type", "LOAD")
        put("autoplay", true)
        put("currentTime", 0)
        putJsonObject("media") {
            put("contentId", url)
            put("streamType", "BUFFERED")
            put("contentType", contentType)
            putJsonObject("metadata") {
                put("type", 0)
                put("metadataType", 0)
                put("title", title)
            }
        }
    }
}
