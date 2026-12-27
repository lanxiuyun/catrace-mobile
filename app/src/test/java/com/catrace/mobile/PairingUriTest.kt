package com.catrace.mobile

import com.catrace.mobile.core.PairingConfig
import com.catrace.mobile.core.PairingUri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingUriTest {
    @Test
    fun parsesEncodedPairingUri() {
        val raw = "catrace://pair?url=http%3A%2F%2F192.168.1.20%3A26527&token=abc123&name=My%20PC"
        val config = PairingUri.parse(raw).getOrThrow()
        assertEquals("http://192.168.1.20:26527", config.baseUrl)
        assertEquals("abc123", config.token)
        assertEquals("My PC", config.desktopName)
    }

    @Test
    fun parsesUnencodedPairingUri() {
        val raw = "catrace://pair?url=http://192.168.1.20:26527/&token=t0ken"
        val config = PairingUri.parse(raw).getOrThrow()
        assertEquals("http://192.168.1.20:26527", config.baseUrl)
        assertEquals("t0ken", config.token)
        assertEquals("", config.desktopName)
    }

    @Test
    fun roundTripsThroughToUri() {
        val original = PairingConfig("http://10.0.0.5:26527", "secret-token", "书房电脑")
        val parsed = PairingUri.parse(PairingUri.toUri(original)).getOrThrow()
        assertEquals(original, parsed)
    }

    @Test
    fun rejectsWrongSchemeAndHost() {
        assertTrue(PairingUri.parse("http://pair?url=http://a&token=b").isFailure)
        assertTrue(PairingUri.parse("catrace://other?url=http://a&token=b").isFailure)
        assertTrue(PairingUri.parse("").isFailure)
    }

    @Test
    fun rejectsMissingFields() {
        val missingToken = PairingUri.parse("catrace://pair?url=http%3A%2F%2F192.168.1.2%3A26527")
        assertFalse(missingToken.isSuccess)
        assertEquals("配对链接缺少配对令牌", missingToken.exceptionOrNull()?.message)

        val missingUrl = PairingUri.parse("catrace://pair?token=abc")
        assertEquals("配对链接缺少电脑地址", missingUrl.exceptionOrNull()?.message)
    }

    @Test
    fun validatesManualInput() {
        assertTrue(PairingUri.validate("ftp://host", "token").isFailure)
        assertTrue(PairingUri.validate("http://", "token").isFailure)
        assertTrue(PairingUri.validate("http://host:1", "  ").isFailure)
        val ok = PairingUri.validate(" http://192.168.0.9:26527/ ", " tok ", " 桌面 ").getOrThrow()
        assertEquals("http://192.168.0.9:26527", ok.baseUrl)
        assertEquals("tok", ok.token)
        assertEquals("桌面", ok.desktopName)
    }
}
