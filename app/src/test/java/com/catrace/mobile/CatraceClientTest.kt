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
}
