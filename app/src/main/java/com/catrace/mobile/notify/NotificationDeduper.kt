package com.catrace.mobile.notify

/**
 * Suppresses identical notification updates for the same system key within a short window.
 * Pure Kotlin so it can be covered by JVM unit tests.
 */
class NotificationDeduper(
    private val windowMs: Long = 10_000,
    private val maxEntries: Int = 200,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private data class Seen(val content: String, val at: Long)

    private val seen = LinkedHashMap<String, Seen>()

    fun shouldForward(key: String, content: String): Boolean {
        val now = clock()
        prune(now)
        val prev = seen[key]
        if (prev != null && prev.content == content && now - prev.at < windowMs) return false
        seen[key] = Seen(content, now)
        trim()
        return true
    }

    private fun prune(now: Long) {
        val iterator = seen.entries.iterator()
        while (iterator.hasNext()) {
            if (now - iterator.next().value.at >= windowMs) iterator.remove()
        }
    }

    private fun trim() {
        while (seen.size > maxEntries) {
            val first = seen.keys.iterator().next()
            seen.remove(first)
        }
    }
}
