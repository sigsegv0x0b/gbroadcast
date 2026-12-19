package app.homebroadcast.data

import kotlinx.serialization.Serializable

/** A Google Cast device (Google Home / Mini / Nest / Cast-enabled TV) on the LAN. */
data class Speaker(
    val id: String,
    val name: String,
    val model: String,
    val host: String,
    val port: Int = 8009,
    val manual: Boolean = false,
    val serviceName: String? = null,
)

/** Receiver-level volume: level is 0..1, muted is the speaker's mute flag. */
data class Volume(val level: Float, val muted: Boolean)

/** Info about the last recorded message. */
data class ClipInfo(
    val durationMs: Long,
    val sizeBytes: Int,
    val filePath: String,
)

@Serializable
data class ManualSpeaker(
    val id: String,
    val name: String,
    val model: String,
    val host: String,
    val port: Int = 8009,
) {
    fun toSpeaker() = Speaker(
        id = id,
        name = name,
        model = model,
        host = host,
        port = port,
        manual = true,
    )
}
