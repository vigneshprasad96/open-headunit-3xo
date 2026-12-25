package com.andrerinas.openheadunit.carplay

/**
 * Tells a held steering-wheel button from separate presses. TopWay repeats a held media key about
 * every 0.24 s (2.6.2 drive log, 2026-12-25: one "previous" arrived five times 221–241 ms apart),
 * and every copy reached the iPhone as its own press. A press of the same key within [windowMs] of
 * the last one, accepted or not, belongs to the same hold and is dropped; a hold that goes on keeps
 * being dropped. Two deliberate presses are further apart than that.
 */
internal class WheelRepeatGuard(private val windowMs: Long = WINDOW_MS) {
    private var lastKey = NONE
    private var lastAt = 0L

    /** True when [key] at [nowMs] (uptime) is a new press to send, false when it repeats a held one. */
    fun accept(key: Int, nowMs: Long): Boolean {
        val repeat = key == lastKey && nowMs - lastAt in 0 until windowMs
        lastKey = key
        lastAt = nowMs
        return !repeat
    }

    companion object {
        const val WINDOW_MS = 300L
        private const val NONE = Int.MIN_VALUE
    }
}
