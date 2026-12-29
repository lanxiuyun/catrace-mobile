package com.catrace.mobile

import com.catrace.mobile.core.ActivityDayBitmap
import com.catrace.mobile.core.ActivityDeviceRecords
import com.catrace.mobile.core.ActivitySyncCodec
import com.catrace.mobile.core.ActivitySyncRequest
import com.catrace.mobile.core.CatraceClient
import com.catrace.mobile.core.MinuteRecord
import com.catrace.mobile.core.ScreenMinuteTracker
import com.catrace.mobile.core.SettledMinute
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivitySyncTest {
    @Test
    fun bitmapsRoundTripAndClipToWindow() {
        val base = 1_700_000_000L / 60 * 60
        val rows = listOf(
            MinuteRecord("android-1", base, false),
            MinuteRecord("android-1", base + 60, true),
            MinuteRecord("android-1", base + 3600, true),
        )
        val encoded = ActivitySyncCodec.encode(rows)
        assertEquals(1, encoded.size)
        assertEquals("android-1", encoded[0].deviceId)
        assertEquals(rows, ActivitySyncCodec.decode(encoded[0], base - 60, base + 7200))
        assertEquals(
            listOf(MinuteRecord("android-1", base, false)),
            ActivitySyncCodec.decode(encoded[0], base - 60, base + 60),
        )
    }

    @Test
    fun windowCoversSevenDaysEndingAtNextMinute() {
        val now = 1_700_000_000L
        val (start, end) = ActivitySyncCodec.window(now)
        assertEquals((now / 60 + 1) * 60, end)
        assertEquals(end - 7 * 86_400L, start)
    }

    @Test
    fun malformedBitmapIsSkipped() {
        val broken = ActivityDeviceRecords(
            "android-1",
            mapOf("2023-11-14" to ActivityDayBitmap(known = "not base64", active = "")),
        )
        assertTrue(ActivitySyncCodec.decode(broken, 0, Long.MAX_VALUE).isEmpty())
    }

    @Test
    fun trackerRequiresFifteenSecondsOfScreenOnInAMinute() {
        val minuteMs = 1_700_000_040_000L / 60_000L * 60_000L
        val tracker = ScreenMinuteTracker()
        tracker.onSample(minuteMs, 0, true)
        var settled: SettledMinute? = null
        for (i in 1..60) {
            settled = tracker.onSample(minuteMs + i * 1000L, i * 1000L, i <= 13)
        }
        assertNotNull(settled)
        assertEquals(minuteMs / 1000, settled!!.timestamp)
        assertFalse(settled!!.active)

        val activeTracker = ScreenMinuteTracker()
        activeTracker.onSample(minuteMs, 0, true)
        var activeSettled: SettledMinute? = null
        for (i in 1..60) {
            activeSettled = activeTracker.onSample(minuteMs + i * 1000L, i * 1000L, i <= 14)
        }
        assertTrue(activeSettled!!.active)
    }

    @Test
    fun syncClientPostsRecordsAndParsesResponse() = runBlocking {
        val server = MockWebServer()
        server.start()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"ok":true,"deviceId":"desktop-1","records":[{"deviceId":"desktop-1","days":{"2023-11-14":{"known":"AA==","active":"AA=="}}}]}""",
            ),
        )
        val client = CatraceClient(server.url("/").toString().trimEnd('/'), "test-token")
        try {
            val response = client.syncActivity(
                ActivitySyncRequest(
                    deviceId = "android-1",
                    deviceName = "Phone",
                    records = listOf(ActivityDeviceRecords("android-1")),
                ),
            )
            assertEquals(true, response.ok)
            assertEquals("desktop-1", response.deviceId)
            val request = server.takeRequest()
            assertEquals("/v1/activity/sync", request.path)
            assertEquals("Bearer test-token", request.getHeader("Authorization"))
            assertTrue(request.body.readUtf8().contains("\"deviceId\":\"android-1\""))
        } finally {
            client.close()
            server.shutdown()
        }
    }
}
