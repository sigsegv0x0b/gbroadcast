package app.homebroadcast.cast

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class CastException(message: String) : Exception(message)

/**
 * A Cast v2 sender connection to one device on port 8009 (TLS, self-signed cert).
 * Handles heartbeat PING/PONG, request/response matching by requestId, and
 * forwards MEDIA_STATUS events to [onMediaStatus].
 */
class CastClient(private val host: String, private val port: Int = 8009) {
    private val writeLock = Any()
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<JsonObject>>()
    private val requestIds = AtomicInteger(0)

    @Volatile
    private var socket: SSLSocket? = null

    @Volatile
    private var closed = false

    @Volatile
    var onMediaStatus: ((JsonObject) -> Unit)? = null

    fun connect(timeoutMs: Int = 6000) {
        val raw = Socket()
        raw.tcpNoDelay = true
        raw.connect(InetSocketAddress(host, port), timeoutMs)
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf<TrustManager>(TrustAllManager), SecureRandom())
        val ssl = ctx.socketFactory.createSocket(raw, host, port, true) as SSLSocket
        // Allow the full connect timeout for the handshake (Wi-Fi speakers can be
        // slow to answer when busy), then switch to a short poll timeout for reads.
        ssl.soTimeout = maxOf(timeoutMs, 3000)
        try {
            ssl.startHandshake()
        } catch (e: Exception) {
            try {
                ssl.close()
            } catch (_: Exception) {
            }
            throw IOException("TLS handshake with $host failed", e)
        }
        ssl.soTimeout = 500
        socket = ssl
        Thread({ readLoop(ssl) }, "cast-reader-$host").apply {
            isDaemon = true
            start()
        }
    }

    fun isConnected(): Boolean = !closed && socket != null

    fun send(destinationId: String, namespace: String, payload: JsonObject) {
        val s = socket ?: throw IOException("Not connected")
        val frame = CastProto.encodeFrame(
            CastMessage(
                sourceId = SENDER_ID,
                destinationId = destinationId,
                namespace = namespace,
                payloadUtf8 = payload.toString(),
            )
        )
        synchronized(writeLock) {
            try {
                s.outputStream.write(frame)
                s.outputStream.flush()
            } catch (e: Exception) {
                throw IOException("Connection to $host lost", e)
            }
        }
    }

    /** Sends a request with a fresh requestId and waits for the matching response. */
    suspend fun request(
        destinationId: String,
        namespace: String,
        payload: JsonObject,
        timeoutMs: Long = 5000,
    ): JsonObject {
        val id = requestIds.incrementAndGet()
        val deferred = CompletableDeferred<JsonObject>()
        pending[id] = deferred
        try {
            val withId = buildJsonObject {
                for ((k, v) in payload) put(k, v)
                put("requestId", id)
            }
            send(destinationId, namespace, withId)
            val resp = withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: throw IOException("Timed out waiting for the speaker at $host")
            if (resp.string("type") == "INVALID_REQUEST") {
                throw CastException("Speaker rejected the request")
            }
            return resp
        } finally {
            pending.remove(id)
        }
    }

    fun close() {
        val wasClosed = closed
        closed = true
        val s = socket
        if (!wasClosed && s != null) {
            try {
                send(RECEIVER_ID, NS.CONNECTION, CastJson.closePayload())
            } catch (_: Exception) {
            }
        }
        try {
            s?.close()
        } catch (_: Exception) {
        }
        failAllPending()
    }

    private fun failAllPending() {
        val keys = pending.keys.toList()
        for (k in keys) {
            pending.remove(k)?.completeExceptionally(IOException("Connection to $host closed"))
        }
    }

    private fun readLoop(s: SSLSocket) {
        val input = try {
            s.inputStream
        } catch (_: Exception) {
            onConnectionLost()
            return
        }
        var buf = ByteArray(16384)
        var size = 0
        val tmp = ByteArray(8192)
        while (!closed) {
            val n = try {
                input.read(tmp)
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: Exception) {
                break
            }
            if (n < 0) break
            if (size + n > buf.size) {
                buf = buf.copyOf(maxOf(buf.size * 2, size + n))
            }
            System.arraycopy(tmp, 0, buf, size, n)
            size += n

            var pos = 0
            while (size - pos >= 4) {
                val len = try {
                    CastProto.frameLength(buf, pos)
                } catch (_: Exception) {
                    onConnectionLost()
                    return
                }
                if (size - pos < 4 + len) break
                val msg = try {
                    CastProto.decode(buf, pos + 4, len)
                } catch (_: Exception) {
                    null
                }
                pos += 4 + len
                if (msg != null) handleMessage(msg)
            }
            if (pos > 0) {
                System.arraycopy(buf, pos, buf, 0, size - pos)
                size -= pos
                if (buf.size > 65536 && size < 16384) buf = buf.copyOf(16384)
            }
        }
        onConnectionLost()
    }

    private fun onConnectionLost() {
        closed = true
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        failAllPending()
    }

    private fun handleMessage(msg: CastMessage) {
        val obj = CastJson.parseObject(msg.payloadUtf8) ?: return
        when (msg.namespace) {
            NS.HEARTBEAT -> {
                if (obj.string("type") == "PING") {
                    try {
                        send(msg.sourceId, NS.HEARTBEAT, buildJsonObject { put("type", "PONG") })
                    } catch (_: Exception) {
                    }
                }
                return
            }
            NS.MEDIA -> {
                if (obj.string("type") == "MEDIA_STATUS") {
                    try {
                        onMediaStatus?.invoke(obj)
                    } catch (_: Exception) {
                    }
                }
            }
        }
        val rid = obj.number("requestId")?.toInt()
        if (rid != null && rid > 0) {
            pending.remove(rid)?.complete(obj)
        }
    }

    private object TrustAllManager : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
