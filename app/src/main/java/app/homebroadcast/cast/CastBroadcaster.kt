package app.homebroadcast.cast

import app.homebroadcast.data.Speaker
import app.homebroadcast.data.Volume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

enum class Phase { CONNECTING, READING_VOLUME, SETTING_VOLUME, LAUNCHING, PLAYING, RESTORING_VOLUME, DONE, FAILED }

data class SpeakerProgress(
    val phase: Phase,
    val original: Volume? = null,
    val target: Float? = null,
    val error: String? = null,
    val restored: Boolean = true,
)

/**
 * Broadcasts one recorded clip to one speaker:
 *  1. read the speaker's current volume (level + mute)
 *  2. set the broadcast volume (unmuted)
 *  3. launch the Default Media Receiver and LOAD the clip URL
 *  4. wait for playback to finish
 *  5. restore the original volume (always, even on failure/cancel) and stop the receiver
 */
class CastBroadcaster(private val connectTimeoutMs: Int = 6000) {

    suspend fun broadcast(
        speaker: Speaker,
        url: String,
        contentType: String,
        durationMs: Long,
        targetVolume: Float,
        onProgress: (SpeakerProgress) -> Unit,
    ): SpeakerProgress = withContext(Dispatchers.IO) {
        val client = CastClient(speaker.host, speaker.port)
        val target = targetVolume.coerceIn(0f, 1f)
        val seenPlaying = AtomicBoolean(false)
        val finishedReason = AtomicReference<String?>(null)

        var original: Volume? = null
        var sessionId: String? = null
        var transportId: String? = null
        var error: String? = null
        var cancelled = false

        client.onMediaStatus = { json ->
            val info = CastJson.parseMediaStatus(json)
            if (info != null) {
                val first = info.states.firstOrNull()
                if (first == null) {
                    // The receiver drops the media entry once playback finished.
                    if (seenPlaying.get()) finishedReason.compareAndSet(null, "FINISHED")
                } else {
                    if (first.playerState == "PLAYING") seenPlaying.set(true)
                    if (first.playerState == "IDLE" && first.idleReason != null) {
                        finishedReason.compareAndSet(null, first.idleReason)
                    }
                }
            }
        }

        try {
            onProgress(SpeakerProgress(Phase.CONNECTING, target = target))
            connectWithRetry(client)
            client.send(RECEIVER_ID, NS.CONNECTION, CastJson.connectPayload())

            onProgress(SpeakerProgress(Phase.READING_VOLUME, target = target))
            val statusResp = client.request(RECEIVER_ID, NS.RECEIVER, CastJson.getStatusPayload(), 6000)
            val orig = CastJson.parseVolume(statusResp)
                ?: throw CastException("Speaker didn't report its volume")
            original = orig

            onProgress(SpeakerProgress(Phase.SETTING_VOLUME, original = orig, target = target))
            val volResp = client.request(RECEIVER_ID, NS.RECEIVER, CastJson.setVolumePayload(target, false), 6000)
            val after = CastJson.parseVolume(volResp)
            if (after != null && abs(after.level - target) > 0.08f) {
                throw CastException("Speaker didn't change its volume")
            }

            onProgress(SpeakerProgress(Phase.LAUNCHING, original = orig, target = target))
            val launchResp = client.request(RECEIVER_ID, NS.RECEIVER, CastJson.launchPayload(), 15_000)
            val app = CastJson.parseApp(launchResp)
                ?: throw CastException("Couldn't start the media receiver")
            sessionId = app.sessionId
            transportId = app.transportId

            client.send(app.transportId, NS.CONNECTION, CastJson.connectPayload())
            delay(200)

            val loadResp = client.request(
                app.transportId,
                NS.MEDIA,
                CastJson.loadPayload(url, contentType, "Home Broadcast"),
                15_000,
            )
            val loadType = loadResp.string("type")
            if (loadType != "MEDIA_STATUS") {
                throw CastException("Speaker couldn't load the message" + (loadType?.let { " ($it)" } ?: ""))
            }
            onProgress(SpeakerProgress(Phase.PLAYING, original = orig, target = target))

            val deadline = System.nanoTime() + (durationMs + 15_000L) * 1_000_000L
            var lastPoll = 0L
            while (true) {
                val reason = finishedReason.get()
                if (reason != null) {
                    if (reason == "ERROR") throw CastException("Speaker failed to play the message")
                    if (reason == "INTERRUPTED") throw CastException("Playback was interrupted on the speaker")
                    break
                }
                val now = System.nanoTime()
                if (now > deadline) throw CastException("Playback timed out")
                if (now - lastPoll > 500_000_000L) {
                    lastPoll = now
                    try {
                        val st = client.request(app.transportId, NS.MEDIA, CastJson.getStatusPayload(), 3000)
                        val first = CastJson.parseMediaStatus(st)?.states?.firstOrNull()
                        if (first == null) {
                            if (seenPlaying.get()) break
                        } else {
                            if (first.playerState == "PLAYING") seenPlaying.set(true)
                            if (first.playerState == "IDLE") {
                                if (first.idleReason == "ERROR") throw CastException("Speaker failed to play the message")
                                if (seenPlaying.get() || first.idleReason != null) break
                            }
                        }
                    } catch (e: CastException) {
                        throw e
                    } catch (_: Exception) {
                        // Poll failed; pushed events may still complete playback.
                    }
                }
                delay(100)
            }
        } catch (ce: CancellationException) {
            cancelled = true
            throw ce
        } catch (e: Exception) {
            error = e.message?.takeIf { it.isNotBlank() } ?: "Broadcast failed"
        } finally {
            withContext(NonCancellable) {
                var restored = original == null
                val orig = original
                if (orig != null && client.isConnected()) {
                    onProgress(SpeakerProgress(Phase.RESTORING_VOLUME, original = orig, target = target))
                    restored = restoreVolume(client, orig)
                }
                val sid = sessionId
                if (sid != null && client.isConnected()) {
                    try {
                        client.request(RECEIVER_ID, NS.RECEIVER, CastJson.stopPayload(sid), 3000)
                    } catch (_: Exception) {
                    }
                }
                val tid = transportId
                if (tid != null && client.isConnected()) {
                    try {
                        client.send(tid, NS.CONNECTION, CastJson.closePayload())
                    } catch (_: Exception) {
                    }
                }
                client.close()
                if (!cancelled) {
                    val err = error
                    if (err != null) {
                        onProgress(
                            SpeakerProgress(
                                Phase.FAILED,
                                original = orig,
                                target = target,
                                error = err,
                                restored = restored,
                            )
                        )
                    } else {
                        onProgress(
                            SpeakerProgress(
                                Phase.DONE,
                                original = orig,
                                target = target,
                                restored = restored,
                            )
                        )
                    }
                }
            }
        }
        if (error != null) {
            SpeakerProgress(Phase.FAILED, original = original, target = target, error = error, restored = true)
        } else {
            SpeakerProgress(Phase.DONE, original = original, target = target, restored = true)
        }
    }

    /** Speakers occasionally drop/refuse a TLS connection when busy; retry the handshake. */
    private suspend fun connectWithRetry(client: CastClient) {
        var lastError: Exception? = null
        repeat(3) { attempt ->
            try {
                client.connect(connectTimeoutMs)
                return
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                lastError = e
                if (attempt < 2) delay(500)
            }
        }
        throw lastError ?: java.io.IOException("Couldn't connect to the speaker")
    }

    private suspend fun restoreVolume(client: CastClient, original: Volume): Boolean {
        repeat(3) { attempt ->
            try {
                val resp = client.request(
                    RECEIVER_ID,
                    NS.RECEIVER,
                    CastJson.setVolumePayload(original.level, original.muted),
                    4000,
                )
                val vol = CastJson.parseVolume(resp)
                if (vol != null && abs(vol.level - original.level) <= 0.03f && vol.muted == original.muted) {
                    return true
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
            }
            if (attempt < 2) delay(300)
        }
        return false
    }
}
