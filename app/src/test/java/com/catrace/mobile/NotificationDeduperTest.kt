package com.catrace.mobile

import com.catrace.mobile.notify.NotificationDeduper
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationDeduperTest {
    @Test
    fun suppressesSameContentWithinWindow() {
        var now = 1_000L
        val deduper = NotificationDeduper(windowMs = 10_000, clock = { now })
        assertTrue(deduper.shouldForward("key", "a"))
        now += 1_000
        assertFalse(deduper.shouldForward("key", "a"))
        now += 10_000
        assertTrue(deduper.shouldForward("key", "a"))
    }

    @Test
    fun forwardsChangedContentAndDifferentKeys() {
        var now = 1_000L
        val deduper = NotificationDeduper(windowMs = 10_000, clock = { now })
        assertTrue(deduper.shouldForward("key", "a"))
        assertTrue(deduper.shouldForward("key", "b"))
        assertTrue(deduper.shouldForward("other", "a"))
        now += 2_000
        assertFalse(deduper.shouldForward("key", "b"))
    }

    @Test
    fun trimsOldEntries() {
        val deduper = NotificationDeduper(windowMs = 10_000, maxEntries = 2, clock = { 0L })
        assertTrue(deduper.shouldForward("k1", "a"))
        assertTrue(deduper.shouldForward("k2", "a"))
        assertTrue(deduper.shouldForward("k3", "a"))
        // k1 was evicted, so it is treated as new
        assertTrue(deduper.shouldForward("k1", "a"))
        assertFalse(deduper.shouldForward("k3", "a"))
    }
}
