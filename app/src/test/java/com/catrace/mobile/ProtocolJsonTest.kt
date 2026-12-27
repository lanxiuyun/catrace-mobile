package com.catrace.mobile

import com.catrace.mobile.core.CatraceJson
import com.catrace.mobile.core.CommandEnvelope
import com.catrace.mobile.core.EventType
import com.catrace.mobile.core.MobileEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ProtocolJsonTest {
    @Test
    fun serializesPresenceEventCompactly() {
        val event = MobileEvent(
            type = EventType.PRESENCE,
            deviceId = "d1",
            deviceName = "Pixel",
            id = "p1",
            screenOn = false,
            at = 99L,
        )
        val json = CatraceJson.encodeToString(MobileEvent.serializer(), event)
        assertFalse(json.contains("null"))
        assertFalse(json.contains("title"))
        assertEquals(true, json.contains("\"screenOn\":false"))
        assertEquals(true, json.contains("\"type\":\"presence\""))
    }

    @Test
    fun ignoresUnknownCommandFields() {
        val raw = """{"commands":[{"id":"c1","kind":"reply","text":"hi","extra":42}],"unknown":true}"""
        val envelope = CatraceJson.decodeFromString(CommandEnvelope.serializer(), raw)
        assertEquals(1, envelope.commands.size)
        assertEquals("reply", envelope.commands[0].kind)
        assertEquals("hi", envelope.commands[0].text)
    }
}
