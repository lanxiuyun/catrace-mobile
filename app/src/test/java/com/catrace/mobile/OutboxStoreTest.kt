package com.catrace.mobile

import com.catrace.mobile.core.EventType
import com.catrace.mobile.core.MobileEvent
import com.catrace.mobile.core.OutboxStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OutboxStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun event(type: String, id: String? = null, title: String? = "t", screenOn: Boolean? = null) =
        MobileEvent(
            type = type,
            deviceId = "device-1",
            deviceName = "Test Phone",
            id = id,
            title = title,
            screenOn = screenOn,
        )

    @Test
    fun preservesFifoOrderWhilePeeking() {
        val store = OutboxStore(temp.newFile("outbox.json"))
        store.enqueue(event(EventType.PRESENCE, "p1", screenOn = true))
        store.enqueue(event(EventType.NOTIFICATION, "n1", title = "hello"))

        assertEquals(2, store.size())
        assertEquals("p1", store.peek()?.id)
        assertTrue(store.removeById("p1"))
        assertEquals("n1", store.peek()?.id)
        assertTrue(store.removeById("n1"))
        assertNull(store.peek())
    }

    @Test
    fun coalescesPendingPresenceEventsToLatest() {
        val store = OutboxStore(temp.newFile("outbox.json"))
        store.enqueue(event(EventType.PRESENCE, "p1", screenOn = true))
        store.enqueue(event(EventType.NOTIFICATION, "n1", title = "hello"))
        store.enqueue(event(EventType.PRESENCE, "p2", screenOn = false))

        val snapshot = store.snapshot()
        assertEquals(2, snapshot.size)
        assertEquals("n1", snapshot[0].id)
        assertEquals("p2", snapshot[1].id)
        assertEquals(false, snapshot[1].screenOn)
        // stale ack must not remove the newer presence event
        assertEquals(false, store.removeById("p1"))
        assertEquals("n1", store.peek()?.id)
        assertTrue(store.removeById("n1"))
        assertEquals("p2", store.peek()?.id)
    }

    @Test
    fun dropsStaleNotificationsButKeepsPresenceAndRecentOnes() {
        val store = OutboxStore(temp.newFile("outbox.json"))
        val now = 1_700_000_000_000L
        store.enqueue(event(EventType.NOTIFICATION, "n-old").copy(at = now - 6 * 60_000L))
        store.enqueue(event(EventType.NOTIFICATION, "n-new").copy(at = now - 60_000L))
        store.enqueue(event(EventType.PRESENCE, "p1", screenOn = true).copy(at = now - 60 * 60_000L))
        store.enqueue(event(EventType.REPLY_RESULT, "r1").copy(at = now - 60 * 60_000L))

        assertEquals(1, store.dropStaleNotifications(now))
        assertEquals(listOf("n-new", "p1", "r1"), store.snapshot().map { it.id })
    }

    @Test
    fun persistsAndReloadsFromDisk() {
        val file = temp.newFile("outbox.json")
        file.writeText("") // simulate empty/broken file first
        val first = OutboxStore(file)
        first.enqueue(event(EventType.NOTIFICATION, "n1", title = "保留我"))
        first.enqueue(event(EventType.REPLY_RESULT, "r1", title = null))

        val second = OutboxStore(file)
        val snapshot = second.snapshot()
        assertEquals(listOf("n1", "r1"), snapshot.map { it.id })
        assertEquals("保留我", snapshot[0].title)
        assertEquals("reply-result", snapshot[1].type)
    }

    @Test
    fun assignsIdWhenMissingAndCapsSize() {
        val store = OutboxStore(temp.newFile("outbox.json"), maxItems = 2)
        val stored = store.enqueue(event(EventType.NOTIFICATION))
        assertNotNull(stored.id)
        store.enqueue(event(EventType.NOTIFICATION, "n2"))
        store.enqueue(event(EventType.NOTIFICATION, "n3"))
        assertEquals(listOf("n2", "n3"), store.snapshot().map { it.id })
    }

    @Test
    fun toleratesCorruptFile() {
        val file = temp.newFile("outbox.json")
        file.writeText("{not json")
        val store = OutboxStore(file)
        assertEquals(0, store.size())
        store.enqueue(event(EventType.NOTIFICATION, "n1"))
        assertEquals(1, OutboxStore(file).size())
    }
}
