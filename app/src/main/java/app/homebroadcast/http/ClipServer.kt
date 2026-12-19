package app.homebroadcast.http

import android.util.Log
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Tiny HTTP server on the phone that serves the current recorded clip to the
 * speakers on the LAN. Supports GET/HEAD and single-range requests (206), which
 * the Cast receiver uses for progressive audio playback.
 */
class ClipServer(private val preferredPort: Int = 8765) {
    private var serverSocket: ServerSocket? = null
    private var executor: ExecutorService? = null

    @Volatile
    private var running = false

    @Volatile
    private var clip: ByteArray? = null

    @Volatile
    private var contentType: String = "audio/mp4"

    @Volatile
    private var token: String = ""

    val port: Int get() = serverSocket?.localPort ?: 0

    @Synchronized
    fun start() {
        if (running) return
        val ss = try {
            ServerSocket(preferredPort)
        } catch (_: Exception) {
            try {
                ServerSocket(0)
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't start clip server", e)
                return
            }
        }
        serverSocket = ss
        executor = Executors.newCachedThreadPool()
        running = true
        Thread({ acceptLoop(ss) }, "clip-server").apply {
            isDaemon = true
            start()
        }
    }

    /** Publishes a new clip; returns the random URL token that becomes part of its path. */
    fun setClip(bytes: ByteArray, contentType: String = "audio/mp4"): String {
        this.contentType = contentType
        token = UUID.randomUUID().toString().replace("-", "").substring(0, 12)
        clip = bytes
        return token
    }

    /** Full URL for the current clip; [authorityOverride] (debug/test only) replaces "host:port". */
    fun url(host: String, authorityOverride: String? = null): String? {
        if (clip == null || token.isEmpty()) return null
        val authority = if (!authorityOverride.isNullOrBlank()) authorityOverride else "$host:$port"
        return "http://$authority/$token/message.m4a"
    }

    @Synchronized
    fun stop() {
        running = false
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        executor?.shutdownNow()
        executor = null
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running) {
            val sock = try {
                ss.accept()
            } catch (_: Exception) {
                if (!running) break else continue
            }
            try {
                executor?.execute { handle(sock) }
            } catch (_: Exception) {
                try {
                    sock.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun handle(sock: Socket) {
        try {
            sock.soTimeout = 5000
            sock.tcpNoDelay = true
            val input = BufferedInputStream(sock.getInputStream())
            val requestLine = readLine(input) ?: return
            val headers = HashMap<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) {
                    headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                }
            }
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val path = parts[1].substringBefore('?')
            val out = sock.getOutputStream()

            if (method != "GET" && method != "HEAD") {
                respond(out, 405, "Method Not Allowed", mapOf("Content-Length" to "0"), ByteArray(0), headOnly = method == "HEAD")
                return
            }
            val data = clip
            if (data == null || path != "/$token/message.m4a") {
                respond(out, 404, "Not Found", mapOf("Content-Length" to "0"), ByteArray(0), headOnly = method == "HEAD")
                return
            }
            val total = data.size.toLong()
            val baseHeaders = linkedMapOf(
                "Content-Type" to contentType,
                "Accept-Ranges" to "bytes",
                "Cache-Control" to "no-store",
                "Access-Control-Allow-Origin" to "*",
            )
            val headOnly = method == "HEAD"
            when (val outcome = HttpRange.parse(headers["range"], total)) {
                is RangeOutcome.Unsatisfiable -> {
                    respond(
                        out,
                        416,
                        "Range Not Satisfiable",
                        mapOf("Content-Range" to "bytes */$total", "Content-Length" to "0"),
                        ByteArray(0),
                        headOnly,
                    )
                    Log.d(TAG, "$method $path -> 416")
                }
                RangeOutcome.Full -> {
                    baseHeaders["Content-Length"] = total.toString()
                    respond(out, 200, "OK", baseHeaders, data, headOnly)
                    Log.d(TAG, "$method $path -> 200 (${data.size} bytes, from ${sock.inetAddress.hostAddress})")
                }
                is RangeOutcome.Partial -> {
                    val start = outcome.range.start.toInt()
                    val end = outcome.range.endInclusive.toInt()
                    val body = data.copyOfRange(start, end + 1)
                    baseHeaders["Content-Length"] = body.size.toString()
                    baseHeaders["Content-Range"] = "bytes $start-$end/$total"
                    respond(out, 206, "Partial Content", baseHeaders, body, headOnly)
                    Log.d(TAG, "$method $path -> 206 $start-$end/${data.size} (from ${sock.inetAddress.hostAddress})")
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "HTTP error: ${e.message}")
        } finally {
            try {
                sock.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun respond(
        out: OutputStream,
        code: Int,
        reason: String,
        headers: Map<String, String>,
        body: ByteArray,
        headOnly: Boolean,
    ) {
        val sb = StringBuilder("HTTP/1.1 $code $reason\r\n")
        for ((k, v) in headers) sb.append(k).append(": ").append(v).append("\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.US_ASCII))
        if (!headOnly && body.isNotEmpty()) out.write(body)
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        var any = false
        while (true) {
            val b = input.read()
            if (b < 0) return if (any) sb.toString() else null
            any = true
            if (b == '\n'.code) break
            if (b != '\r'.code) {
                if (sb.length >= 8192) return null
                sb.append(b.toChar())
            }
        }
        return sb.toString()
    }

    companion object {
        private const val TAG = "ClipServer"
    }
}
