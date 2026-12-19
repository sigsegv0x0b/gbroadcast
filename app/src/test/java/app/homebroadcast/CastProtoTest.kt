package app.homebroadcast

import app.homebroadcast.cast.CastMessage
import app.homebroadcast.cast.CastProto
import app.homebroadcast.cast.CastProtocolException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CastProtoTest {
    @Test
    fun roundTripEncodeDecode() {
        val msg = CastMessage(
            sourceId = "sender-0",
            destinationId = "receiver-0",
            namespace = "urn:x-cast:com.google.cast.receiver",
            payloadUtf8 = """{"type":"GET_STATUS","requestId":1}""",
        )
        val decoded = CastProto.decode(CastProto.encode(msg))
        assertEquals(msg, decoded)
    }

    @Test
    fun handlesUtf8AndLongPayloads() {
        val payload = buildString {
            append("{\"title\":\"Привет ✓ ")
            repeat(500) { append("x") }
            append("\"}")
        }
        val msg = CastMessage("sender-0", "transport-1", "urn:x-cast:com.google.cast.media", payload)
        assertEquals(msg, CastProto.decode(CastProto.encode(msg)))
    }

    @Test
    fun frameStartsWithBigEndianLength() {
        val msg = CastMessage("sender-0", "receiver-0", "ns", "{}")
        val body = CastProto.encode(msg)
        val frame = CastProto.encodeFrame(msg)
        assertEquals(body.size + 4, frame.size)
        assertEquals(body.size, CastProto.frameLength(frame, 0))
        assertArrayEquals(body, frame.copyOfRange(4, frame.size))
    }

    @Test
    fun decodesHandBuiltMessage() {
        // protocol_version=0 (08 00), source_id="sender-0" (12 08 ...),
        // destination_id="receiver-0" (1a 0a ...), namespace="ns" (22 02 6e 73),
        // payload_type=0 (28 00), payload_utf8="{}" (32 02 7b 7d)
        val hex = "0800120873656e6465722d301a0a72656365697665722d3022026e73280032027b7d"
        val bytes = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val msg = CastProto.decode(bytes)
        assertEquals("sender-0", msg.sourceId)
        assertEquals("receiver-0", msg.destinationId)
        assertEquals("ns", msg.namespace)
        assertEquals("{}", msg.payloadUtf8)
        assertEquals(0, msg.protocolVersion)
        assertEquals(0, msg.payloadType)
    }

    @Test
    fun skipsUnknownFieldsOfAllWireTypes() {
        // field 1 varint=0, unknown 64-bit field 7 (tag 0x39) with 8 bytes,
        // unknown 32-bit field 8 (tag 0x45) with 4 bytes, unknown length-delimited
        // field 9 (tag 0x4a) "abc", namespace field 4 = "ns".
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf(0x08, 0x00))
        out.write(byteArrayOf(0x39, 1, 2, 3, 4, 5, 6, 7, 8))
        out.write(byteArrayOf(0x45, 1, 2, 3, 4))
        out.write(byteArrayOf(0x4a, 0x03, 'a'.code.toByte(), 'b'.code.toByte(), 'c'.code.toByte()))
        out.write(byteArrayOf(0x22, 0x02, 'n'.code.toByte(), 's'.code.toByte()))
        val msg = CastProto.decode(out.toByteArray())
        assertEquals("ns", msg.namespace)
    }

    @Test
    fun rejectsTruncatedMessage() {
        assertThrows(CastProtocolException::class.java) {
            CastProto.decode(byteArrayOf(0x12, 0x10, 0x41))
        }
    }

    @Test
    fun rejectsOversizedFrameLength() {
        val header = byteArrayOf(0x7F.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
        assertThrows(CastProtocolException::class.java) { CastProto.frameLength(header, 0) }
    }
}
