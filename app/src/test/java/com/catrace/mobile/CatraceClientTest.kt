package com.catrace.mobile

import com.catrace.mobile.core.CatraceApiException
import com.catrace.mobile.core.CatraceClient
import com.catrace.mobile.core.EventType
import com.catrace.mobile.core.MobileEvent
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class CatraceClientTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun client(): CatraceClient {
        val baseUrl = server.url("/").toString().trimEnd('/')
        return CatraceClient(baseUrl, "test-token")
    }

    private fun authHeader(index: Int = 0): String = server.takeRequest().getHeader("Authorization").orEmpty()

    @Test
    fun pingSendsBearerAndParsesName() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true,"service":"catrace-mobile-bridge","version":1,"name":"书房电脑","future":1}"""))
        val client = client()
        try {
            val pong = client.ping()
            assertEquals(true, pong.ok)
            assertEquals("书房电脑", pong.name)
            val request = server.takeRequest()
            assertEquals("/v1/ping", request.path)
            assertEquals("Bearer test-token", request.getHeader("Authorization"))
        } finally {
            client.close()
        }
    }

    @Test
    fun pingMapsUnauthorizedToFriendlyError() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"unauthorized"}"""))
        val client = client()
        try {
            client.ping()
            fail("expected error")
        } catch (e: CatraceApiException) {
            assertEquals(401, e.status)
            assertEquals("配对令牌不正确", e.message)
        } finally {
            client.close()
        }
    }

    @Test
    fun postEventSendsJsonWithoutNullFields() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true}"""))
        val client = client()
        try {
            client.postEvent(
                MobileEvent(
                    type = EventType.NOTIFICATION,
                    deviceId = "d1",
                    deviceName = "Pixel",
                    id = "e1",
                    packageName = "com.android.mms",
                    appName = "信息",
                    title = "10086",
                    body = "你好",
                    postedAt = 123L,
                    canReply = true,
                    replyKey = "0|com.android.mms|1|k|10",
                ),
            )
            val request = server.takeRequest()
            assertEquals("/v1/mobile/events", request.path)
            assertEquals("Bearer test-token", request.getHeader("Authorization"))
            val body = request.body.readUtf8()
            assertEquals(true, body.contains("\"type\":\"notification\""))
            assertEquals(true, body.contains("\"title\":\"10086\""))
            assertEquals(true, body.contains("\"canReply\":true"))
            assertFalse(body.contains("screenOn"))
            assertFalse(body.contains("null"))
        } finally {
            client.close()
        }
    }

    @Test
    fun pollCommandsParsesEnvelopeAndEncodesDeviceId() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"commands":[{"id":"c1","kind":"reply","channel":"sms","to":"10086","text":"好的","replyKey":"k"}]}""",
            ),
        )
        val client = client()
        try {
            val commands = client.pollCommands("device/1", waitSeconds = 3)
            assertEquals(1, commands.size)
            val command = commands[0]
            assertEquals("c1", command.id)
            assertEquals("sms", command.channel)
            assertEquals("10086", command.to)
            assertEquals("好的", command.text)
            val request = server.takeRequest()
            assertEquals("/v1/mobile/commands?deviceId=device%2F1&wait=3", request.path)
        } finally {
            client.close()
        }
    }

    @Test
    fun pollCommandsTreats204AsEmpty() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))
        val client = client()
        try {
            assertEquals(emptyList<Any>(), client.pollCommands("d1", waitSeconds = 0))
        } finally {
            client.close()
        }
    }

    @Test
    fun serverErrorMapsToHttpMessage() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503).setBody("down"))
        val client = client()
        try {
            client.postEvent(MobileEvent(type = EventType.PRESENCE, deviceId = "d1", deviceName = "Pixel", screenOn = true))
            fail("expected error")
        } catch (e: CatraceApiException) {
            assertEquals(503, e.status)
            assertEquals("电脑端出错（HTTP 503）", e.message)
        } finally {
            client.close()
        }
    }

    @Test
    fun createPairRequestAndStatusUseUnoauthenticatedEndpoints() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true,"requestId":"req-1","desktopName":"书房电脑"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true,"state":"approved","token":"paired-token","desktopName":"书房电脑","port":26527}"""))
        val client = client()
        try {
            val created = client.createPairRequest("dev-1", "Pixel 6")
            assertEquals("req-1", created.requestId)
            val first = server.takeRequest()
            assertEquals("/v1/pair/request", first.path)
            assertEquals(null, first.getHeader("Authorization"))
            val body = first.body.readUtf8()
            assertEquals(true, body.contains("\"deviceId\":\"dev-1\""))
            assertEquals(true, body.contains("\"deviceName\":\"Pixel 6\""))

            val status = client.pairRequestStatus("req-1")
            assertEquals("approved", status.state)
            assertEquals("paired-token", status.token)
            assertEquals("书房电脑", status.desktopName)
            val second = server.takeRequest()
            assertEquals("/v1/pair/request/req-1", second.path)
        } finally {
            client.close()
        }
    }

    @Test
    fun pairInviteEndpointsParseAndConfirm() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true,"invite":{"id":"inv-1","desktopName":"书房电脑"}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true,"invite":null}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true,"token":"paired-token","desktopName":"书房电脑","port":26527}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true}"""))
        val client = client()
        try {
            val invite = client.pollPairInvite("dev-1")
            assertEquals("inv-1", invite?.id)
            val request = server.takeRequest()
            assertEquals("/v1/pair/invite?deviceId=dev-1", request.path)
            assertEquals(null, client.pollPairInvite("dev-1"))
            assertEquals("/v1/pair/invite?deviceId=dev-1", server.takeRequest().path)

            val confirmed = client.confirmPairInvite("inv-1", "dev-1", "Pixel 6")
            assertEquals("paired-token", confirmed.token)
            val confirmRequest = server.takeRequest()
            assertEquals("/v1/pair/invite/confirm", confirmRequest.path)
            val body = confirmRequest.body.readUtf8()
            assertEquals(true, body.contains("\"inviteId\":\"inv-1\""))

            client.rejectPairInvite("inv-2", "dev-1")
            assertEquals("/v1/pair/invite/reject", server.takeRequest().path)
        } finally {
            client.close()
        }
    }
}
