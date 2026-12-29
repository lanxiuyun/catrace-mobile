package com.catrace.mobile.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.TreeMap

/** Pure codec for the 7-day per-device activity bitmaps shared over `/v1/activity/sync`. */
object ActivitySyncCodec {
    const val SYNC_DAYS = 7L
    const val DAY_SECONDS = 86_400L
    const val SLOTS = 1440
    const val BYTES = 180
    const val MIN_ACTIVE_SECONDS = 15

    private val DAY_FORMATTER: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE
    private val UTC_DAY_FORMATTER: DateTimeFormatter = DAY_FORMATTER.withZone(ZoneOffset.UTC)

    /** Rolling window in UTC minute timestamps: `[start, end)`. */
    fun window(nowSec: Long): Pair<Long, Long> {
        val end = (Math.floorDiv(nowSec, 60L) + 1) * 60
        val start = end - SYNC_DAYS * DAY_SECONDS
        return start to end
    }

    fun encode(rows: List<MinuteRecord>): List<ActivityDeviceRecords> {
        val grouped = TreeMap<String, TreeMap<String, Pair<ByteArray, ByteArray>>>()
        for (row in rows) {
            if (row.timestamp % 60 != 0L) continue
            val slot = (Math.floorMod(row.timestamp, DAY_SECONDS) / 60).toInt()
            if (slot !in 0 until SLOTS) continue
            val day = UTC_DAY_FORMATTER.format(Instant.ofEpochSecond(row.timestamp))
            val dayMap = grouped.getOrPut(row.deviceId) { TreeMap() }
            val bits = dayMap.getOrPut(day) { ByteArray(BYTES) to ByteArray(BYTES) }
            setBit(bits.first, slot)
            if (row.active) setBit(bits.second, slot)
        }
        return grouped.map { (deviceId, days) ->
            ActivityDeviceRecords(
                deviceId = deviceId,
                days = days.mapValues { (_, bits) ->
                    ActivityDayBitmap(
                        known = Base64.getEncoder().encodeToString(bits.first),
                        active = Base64.getEncoder().encodeToString(bits.second),
                    )
                },
            )
        }
    }

    fun decode(
        records: ActivityDeviceRecords,
        windowStart: Long,
        windowEnd: Long,
    ): List<MinuteRecord> {
        val deviceId = records.deviceId.trim()
        if (deviceId.isEmpty()) return emptyList()
        val out = ArrayList<MinuteRecord>()
        for ((day, bitmap) in records.days) {
            val date = runCatching { LocalDate.parse(day.trim(), DAY_FORMATTER) }.getOrNull() ?: continue
            val known = runCatching { Base64.getDecoder().decode(bitmap.known.trim()) }.getOrNull() ?: continue
            val active = runCatching { Base64.getDecoder().decode(bitmap.active.trim()) }.getOrNull() ?: continue
            if (known.size != BYTES || active.size != BYTES) continue
            val dayStart = date.atStartOfDay(ZoneOffset.UTC).toEpochSecond()
            for (slot in 0 until SLOTS) {
                if (!bit(known, slot)) continue
                val timestamp = dayStart + slot * 60L
                if (timestamp < windowStart || timestamp >= windowEnd) continue
                out.add(MinuteRecord(deviceId, timestamp, bit(active, slot)))
            }
        }
        out.sortBy { it.timestamp }
        return out
    }

    private fun setBit(bytes: ByteArray, slot: Int) {
        bytes[slot / 8] = (bytes[slot / 8].toInt() or (1 shl (slot % 8))).toByte()
    }

    private fun bit(bytes: ByteArray, slot: Int): Boolean =
        slot / 8 < bytes.size && (bytes[slot / 8].toInt() and (1 shl (slot % 8))) != 0
}

data class SettledMinute(val timestamp: Long, val active: Boolean)

/**
 * Accumulates screen-on time per wall-clock minute and settles a minute once
 * the clock rolls over. Minutes with at least [thresholdSeconds] of screen-on
 * time are active; everything else observed is rest. Unobserved minutes stay
 * unknown (no record written).
 */
class ScreenMinuteTracker(
    private val thresholdSeconds: Int = ActivitySyncCodec.MIN_ACTIVE_SECONDS,
) {
    private var currentMinute: Long? = null
    private var onMillis: Long = 0L
    private var lastElapsedMs: Long? = null
    private var lastScreenOn: Boolean = false

    fun onSample(nowMs: Long, elapsedMs: Long, screenOn: Boolean): SettledMinute? {
        val minute = Math.floorDiv(nowMs, 60_000L) * 60L
        val previousMinute = currentMinute
        if (previousMinute == null) {
            currentMinute = minute
            lastElapsedMs = elapsedMs
            lastScreenOn = screenOn
            return null
        }
        val previousElapsed = lastElapsedMs
        val delta = if (previousElapsed != null) (elapsedMs - previousElapsed).coerceIn(0L, 5_000L) else 0L
        if (minute == previousMinute) {
            if (lastScreenOn) onMillis += delta
            lastElapsedMs = elapsedMs
            lastScreenOn = screenOn
            return null
        }
        if (minute < previousMinute) {
            // Clock moved backwards: drop the stale partial minute.
            currentMinute = minute
            onMillis = 0L
            lastElapsedMs = elapsedMs
            lastScreenOn = screenOn
            return null
        }
        if (lastScreenOn && minute <= previousMinute + 60) onMillis += delta
        val settled = SettledMinute(
            timestamp = previousMinute,
            active = onMillis >= thresholdSeconds * 1000L,
        )
        currentMinute = minute
        onMillis = 0L
        lastElapsedMs = elapsedMs
        lastScreenOn = screenOn
        return settled
    }

    /** Settles the in-progress minute when the service stops. */
    fun flush(): SettledMinute? {
        val previousMinute = currentMinute ?: return null
        val settled = SettledMinute(
            timestamp = previousMinute,
            active = onMillis >= thresholdSeconds * 1000L,
        )
        currentMinute = null
        onMillis = 0L
        lastElapsedMs = null
        return settled
    }
}
