package com.catrace.mobile.core

import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID

/** Small persisted FIFO so events survive brief network outages and process restarts. */
class OutboxStore(
    private val file: File,
    private val maxItems: Int = 200,
) {
    @Serializable
    private data class Persisted(
        val version: Int = 1,
        val events: List<MobileEvent> = emptyList(),
    )

    private val lock = Any()
    private val items = ArrayDeque<MobileEvent>()

    init {
        loadLocked()
    }

    fun enqueue(event: MobileEvent): MobileEvent = synchronized(lock) {
        val withId = if (event.id.isNullOrBlank()) event.copy(id = UUID.randomUUID().toString()) else event
        if (withId.type == EventType.PRESENCE) {
            items.removeAll { it.type == EventType.PRESENCE }
        }
        items.addLast(withId)
        while (items.size > maxItems) items.removeFirst()
        persistLocked()
        withId
    }

    fun size(): Int = synchronized(lock) { items.size }

    fun snapshot(): List<MobileEvent> = synchronized(lock) { items.toList() }

    fun peek(): MobileEvent? = synchronized(lock) { items.firstOrNull() }

    fun removeById(id: String?): Boolean = synchronized(lock) {
        if (id == null) return false
        val removed = items.removeAll { it.id == id }
        if (removed) persistLocked()
        removed
    }

    fun clear() = synchronized(lock) {
        items.clear()
        persistLocked()
    }

    /** Drops queued notifications older than the replay window; returns the removed count. */
    fun dropStaleNotifications(
        nowMs: Long,
        maxAgeMs: Long = STALE_NOTIFICATION_MAX_AGE_MS,
    ): Int = synchronized(lock) {
        val before = items.size
        items.removeAll { it.isStaleNotification(nowMs, maxAgeMs) }
        val removed = before - items.size
        if (removed > 0) persistLocked()
        removed
    }

    private fun loadLocked() {
        if (!file.exists()) return
        val raw = runCatching { file.readText() }.getOrNull() ?: return
        val persisted = runCatching { CatraceJson.decodeFromString(Persisted.serializer(), raw) }.getOrNull() ?: return
        items.addAll(persisted.events.takeLast(maxItems))
    }

    private fun persistLocked() {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(CatraceJson.encodeToString(Persisted.serializer(), Persisted(events = items.toList())))
            if (file.exists() && !file.delete()) {
                file.writeText(tmp.readText())
                tmp.delete()
            } else if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }
}
