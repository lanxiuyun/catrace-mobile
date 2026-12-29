package com.catrace.mobile

import com.catrace.mobile.core.CatraceJson
import com.catrace.mobile.core.Discovery
import com.catrace.mobile.core.PhoneAnnounce
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryTest {
    @Test
    fun parsesDesktopDiscoveryResponse() {
        val desktop = Discovery.parseResponse(
            """{"service":"catrace-mobile-bridge","version":1,"name":"书房电脑","port":26527,"pairing":true}""",
            "192.168.1.20",
        )
        assertEquals("书房电脑", desktop?.name)
        assertEquals("192.168.1.20", desktop?.host)
        assertEquals(26527, desktop?.port)
        assertEquals("http://192.168.1.20:26527", desktop?.url)
    }

    @Test
    fun fallsBackToDefaultNameAndRejectsOtherServices() {
        val fallback = Discovery.parseResponse("""{"service":"catrace-mobile-bridge","name":"","port":26527}""", "10.0.0.5")
        assertEquals("Catrace", fallback?.name)
        assertNull(Discovery.parseResponse("""{"service":"other","name":"x","port":26527}""", "10.0.0.5"))
        assertNull(Discovery.parseResponse("""{"service":"catrace-mobile-bridge","name":"x","port":0}""", "10.0.0.5"))
        assertNull(Discovery.parseResponse("not json", "10.0.0.5"))
    }
    @Test
    fun phoneAnnounceAlwaysEncodesServiceAndVersion() {
        val json = CatraceJson.encodeToString(
            PhoneAnnounce.serializer(),
            PhoneAnnounce(
                service = "catrace-mobile-app",
                version = 1,
                deviceId = "dev-1",
                deviceName = "Pixel 6",
            ),
        )
        assertTrue(json.contains("\"service\":\"catrace-mobile-app\""))
        assertTrue(json.contains("\"version\":1"))
        assertTrue(json.contains("\"deviceId\":\"dev-1\""))
    }

}
