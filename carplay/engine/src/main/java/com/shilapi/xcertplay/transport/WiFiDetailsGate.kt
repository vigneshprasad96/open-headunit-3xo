package com.shilapi.xcertplay.transport

import java.io.File

/**
 * Open Headunit 3XO (2.7.1): holds back the hotspot's Wi-Fi details (0x5703) while the iPhone is already on
 * the hotspot. The 2.7.0 log: an iPhone that joined by itself got the details anyway, and at every later
 * start its saved copy failed the WPA handshake until the password was typed again.
 * If CarPlay does not start within [fallbackMillis], the details are sent after all.
 */
class WiFiDetailsGate(
    private val alreadyJoined: () -> Boolean,
    private val fallbackMillis: Long = FALLBACK_MILLIS,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private var dueAt: Long? = null
    private var fallbackUsed = false

    /** True when the details must not go out now. [startSessionSent]: CarPlay is starting, so no fallback. */
    fun holdBack(startSessionSent: Boolean): Boolean {
        if (fallbackUsed || !runCatching(alreadyJoined).getOrDefault(false)) return false
        if (!startSessionSent && dueAt == null) dueAt = nowMillis() + fallbackMillis
        return true
    }

    fun startSessionSent() { dueAt = null }

    /** True once, when the held-back details are due. */
    fun takeDue(): Boolean {
        val due = dueAt ?: return false
        if (nowMillis() < due) return false
        dueAt = null
        fallbackUsed = true
        return true
    }

    fun pollTimeout(millis: Long): Long {
        val due = dueAt ?: return millis
        return millis.coerceAtMost((due - nowMillis()).coerceAtLeast(1L))
    }

    companion object {
        const val FALLBACK_MILLIS = 12_000L
    }
}

/** Whether a phone is on the unit's own hotspot, from the kernel's neighbour table. */
object HotspotNeighbors {
    fun phoneJoined(interfaceName: String): Boolean =
        runCatching { hasNeighbor(File("/proc/net/arp").readText(), interfaceName) }.getOrDefault(false)

    fun hasNeighbor(table: String, interfaceName: String): Boolean = table.lineSequence().drop(1).any { line ->
        val f = line.trim().split(Regex("\\s+"))
        f.size >= 6 && f[5] == interfaceName && f[3] != "00:00:00:00:00:00" &&
            ((f[2].removePrefix("0x").toIntOrNull(16) ?: 0) and COMPLETE) != 0
    }

    private const val COMPLETE = 0x2
}
