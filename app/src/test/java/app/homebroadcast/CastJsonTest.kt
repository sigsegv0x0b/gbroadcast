package app.homebroadcast

import app.homebroadcast.cast.CastApp
import app.homebroadcast.cast.CastJson
import app.homebroadcast.cast.MediaState
import app.homebroadcast.cast.MediaStatus
import app.homebroadcast.cast.NS
import app.homebroadcast.cast.RECEIVER_ID
import app.homebroadcast.data.Volume
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CastJsonTest {
    private val receiverStatus = """
        {"requestId":1,"type":"RECEIVER_STATUS","status":{"userEq":{"high_shelf":{"frequency":4500.0}},
        "version":2,"volume":{"controlType":"master","level":0.5,"muted":false,"stepInterval":0.02}}}
    """.trimIndent()

    private val receiverStatusWithApp = """
        {"requestId":3,"status":{"applications":[{"appId":"CC1AD845","appType":"WEB",
        "displayName":"Default Media Receiver","sessionId":"a383b3d8-4981","senderConnected":false,
        "statusText":"Default Media Receiver","transportId":"a383b3d8-4981","universalAppId":"CC1AD845"}],
        "volume":{"level":0.25,"muted":false}},"type":"RECEIVER_STATUS"}
    """.trimIndent()

    @Test
    fun parsesVolume() {
        val vol = CastJson.parseVolume(CastJson.parseObject(receiverStatus)!!)
        assertEquals(Volume(0.5f, false), vol)
    }

    @Test
    fun parsesMutedVolume() {
        val json = CastJson.parseObject(
            """{"requestId":2,"type":"RECEIVER_STATUS","status":{"volume":{"level":0.8,"muted":true}}}"""
        )!!
        assertEquals(Volume(0.8f, true), CastJson.parseVolume(json))
    }

    @Test
    fun parsesAppFromLaunchResponse() {
        val app = CastJson.parseApp(CastJson.parseObject(receiverStatusWithApp)!!)
        assertEquals(
            CastApp("CC1AD845", "a383b3d8-4981", "a383b3d8-4981", "Default Media Receiver"),
            app,
        )
    }

    @Test
    fun missingAppReturnsNull() {
        val status = CastJson.parseObject("""{"requestId":3,"status":{"volume":{"level":0.5}}}""")!!
        assertNull(CastJson.parseApp(status))
    }

    @Test
    fun parsesPlayingMediaStatus() {
        val json = CastJson.parseObject(
            """{"type":"MEDIA_STATUS","status":[{"mediaSessionId":1,"playerState":"PLAYING",
               "currentTime":0.72,"media":{"contentId":"http://x/y.m4a","duration":3.25}}],"requestId":0}"""
        )!!
        val status = CastJson.parseMediaStatus(json)
        assertEquals(
            MediaStatus(listOf(MediaState("PLAYING", null, 0.72, 3250L))),
            status,
        )
    }

    @Test
    fun parsesIdleFinishedStatus() {
        val json = CastJson.parseObject(
            """{"type":"MEDIA_STATUS","status":[{"mediaSessionId":1,"playerState":"IDLE",
               "currentTime":0,"idleReason":"FINISHED"}],"requestId":0}"""
        )!!
        val state = CastJson.parseMediaStatus(json)!!.states.single()
        assertEquals("IDLE", state.playerState)
        assertEquals("FINISHED", state.idleReason)
    }

    @Test
    fun parsesEmptyStatusArray() {
        val json = CastJson.parseObject("""{"type":"MEDIA_STATUS","status":[],"requestId":13}""")!!
        assertEquals(MediaStatus(emptyList()), CastJson.parseMediaStatus(json))
    }

    @Test
    fun nonMediaMessageReturnsNull() {
        val json = CastJson.parseObject("""{"type":"LOAD_FAILED","requestId":4}""")!!
        assertNull(CastJson.parseMediaStatus(json))
    }

    @Test
    fun buildsRequests() {
        val setVol = CastJson.setVolumePayload(0.35f, false)
        assertEquals("SET_VOLUME", setVol["type"].toString().trim('"'))
        assertEquals(0.35, setVol["volume"]!!.let { CastJson.parseObject(it.toString())!!["level"].toString().toDouble() }, 0.0001)

        val launch = CastJson.launchPayload()
        assertEquals("CC1AD845", launch["appId"].toString().trim('"'))

        val stop = CastJson.stopPayload("sess-1")
        assertEquals("STOP", stop["type"].toString().trim('"'))
        assertEquals("sess-1", stop["sessionId"].toString().trim('"'))

        val connect = CastJson.connectPayload()
        assertEquals("CONNECT", connect["type"].toString().trim('"'))
        assertNotNull(connect["origin"])

        val load = CastJson.loadPayload("http://192.168.10.50:8765/abc/message.m4a", "audio/mp4", "Home Broadcast")
        assertEquals("LOAD", load["type"].toString().trim('"'))
        val media = CastJson.parseObject(load["media"].toString())!!
        assertEquals("http://192.168.10.50:8765/abc/message.m4a", media["contentId"].toString().trim('"'))
        assertEquals("BUFFERED", media["streamType"].toString().trim('"'))
        assertEquals("audio/mp4", media["contentType"].toString().trim('"'))
    }

    @Test
    fun namespacesMatchCastProtocol() {
        assertEquals("urn:x-cast:com.google.cast.tp.connection", NS.CONNECTION)
        assertEquals("urn:x-cast:com.google.cast.tp.heartbeat", NS.HEARTBEAT)
        assertEquals("urn:x-cast:com.google.cast.receiver", NS.RECEIVER)
        assertEquals("urn:x-cast:com.google.cast.media", NS.MEDIA)
        assertEquals("receiver-0", RECEIVER_ID)
    }

    @Test
    fun parsesInvalidJsonSafely() {
        assertNull(CastJson.parseObject("not json"))
        val obj = CastJson.parseObject("""{"type":"X"}""")!!
        assertFalse(obj.toString().isEmpty())
        assertTrue(CastJson.parseObject("{}") != null)
    }
}
