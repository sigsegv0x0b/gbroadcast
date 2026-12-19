package app.homebroadcast.cast

import java.io.ByteArrayOutputStream

/**
 * Minimal encoder/decoder for the Cast v2 wire format.
 *
 * Every message is a 4-byte big-endian length prefix followed by a protobuf
 * `CastMessage`:
 *   field 1: protocol_version (varint, 0)
 *   field 2: source_id        (string)
 *   field 3: destination_id   (string)
 *   field 4: namespace        (string)
 *   field 5: payload_type     (varint, 0 = STRING)
 *   field 6: payload_utf8     (string, JSON payload)
 */
data class CastMessage(
    val sourceId: String,
    val destinationId: String,
    val namespace: String,
    val payloadUtf8: String,
    val protocolVersion: Int = 0,
    val payloadType: Int = 0,
)

class CastProtocolException(message: String) : Exception(message)

object CastProto {
    private const val MAX_MESSAGE_BYTES = 8 * 1024 * 1024

    fun encode(msg: CastMessage): ByteArray {
        val out = ByteArrayOutputStream(128 + msg.payloadUtf8.length)
        writeVarint(out, (1 shl 3) or 0)
        writeVarint(out, msg.protocolVersion.toLong())
        writeString(out, 2, msg.sourceId)
        writeString(out, 3, msg.destinationId)
        writeString(out, 4, msg.namespace)
        writeVarint(out, (5 shl 3) or 0)
        writeVarint(out, msg.payloadType.toLong())
        writeString(out, 6, msg.payloadUtf8)
        return out.toByteArray()
    }

    fun encodeFrame(msg: CastMessage): ByteArray {
        val body = encode(msg)
        val frame = ByteArray(4 + body.size)
        frame[0] = (body.size ushr 24).toByte()
        frame[1] = (body.size ushr 16).toByte()
        frame[2] = (body.size ushr 8).toByte()
        frame[3] = body.size.toByte()
        System.arraycopy(body, 0, frame, 4, body.size)
        return frame
    }

    fun decode(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): CastMessage {
        if (offset < 0 || length < 0 || offset + length > data.size) {
            throw CastProtocolException("Message slice out of bounds")
        }
        val end = offset + length
        var pos = offset
        var protocolVersion = 0
        var sourceId = ""
        var destinationId = ""
        var namespace = ""
        var payloadType = 0
        var payloadUtf8 = ""

        while (pos < end) {
            val tagResult = readVarint(data, pos, end)
            val tag = tagResult.first
            pos = tagResult.second
            val field = (tag ushr 3).toInt()
            val wireType = (tag and 7L).toInt()
            when (wireType) {
                0 -> {
                    val v = readVarint(data, pos, end)
                    pos = v.second
                    when (field) {
                        1 -> protocolVersion = v.first.toInt()
                        5 -> payloadType = v.first.toInt()
                    }
                }
                2 -> {
                    val lenResult = readVarint(data, pos, end)
                    pos = lenResult.second
                    val len = lenResult.first.toInt()
                    if (len < 0 || pos + len > end) throw CastProtocolException("Bad length-delimited field")
                    when (field) {
                        2 -> sourceId = String(data, pos, len, Charsets.UTF_8)
                        3 -> destinationId = String(data, pos, len, Charsets.UTF_8)
                        4 -> namespace = String(data, pos, len, Charsets.UTF_8)
                        6 -> payloadUtf8 = String(data, pos, len, Charsets.UTF_8)
                    }
                    pos += len
                }
                1 -> {
                    if (pos + 8 > end) throw CastProtocolException("Truncated 64-bit field")
                    pos += 8
                }
                5 -> {
                    if (pos + 4 > end) throw CastProtocolException("Truncated 32-bit field")
                    pos += 4
                }
                else -> throw CastProtocolException("Unsupported wire type $wireType")
            }
        }
        return CastMessage(
            sourceId = sourceId,
            destinationId = destinationId,
            namespace = namespace,
            payloadUtf8 = payloadUtf8,
            protocolVersion = protocolVersion,
            payloadType = payloadType,
        )
    }

    /** Extracts the length of the next frame from a 4-byte big-endian header. */
    fun frameLength(header: ByteArray, offset: Int = 0): Int {
        val len = ((header[offset].toInt() and 0xFF) shl 24) or
            ((header[offset + 1].toInt() and 0xFF) shl 16) or
            ((header[offset + 2].toInt() and 0xFF) shl 8) or
            (header[offset + 3].toInt() and 0xFF)
        if (len < 0 || len > MAX_MESSAGE_BYTES) throw CastProtocolException("Invalid frame length $len")
        return len
    }

    private fun readVarint(data: ByteArray, start: Int, end: Int): Pair<Long, Int> {
        var result = 0L
        var shift = 0
        var pos = start
        while (pos < end && shift < 64) {
            val b = data[pos++].toInt()
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return result to pos
            shift += 7
        }
        throw CastProtocolException("Truncated varint")
    }

    private fun writeVarint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                out.write(v.toInt())
                return
            }
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
    }

    private fun writeString(out: ByteArrayOutputStream, field: Int, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeVarint(out, ((field shl 3) or 2).toLong())
        writeVarint(out, bytes.size.toLong())
        out.write(bytes)
    }
}
