package com.andrerinas.openheadunit.carplay

import org.junit.Assert.assertEquals
import org.junit.Test

class WheelRepeatGuardTest {
    private val previous = 0x15
    private val next = 0x13

    @Test
    fun heldButtonFromTheDriveLogCountsOnce() {
        val guard = WheelRepeatGuard()
        // 2026-12-25 16:48:22.744 .. 23.680: one held "previous".
        val times = longArrayOf(22_744, 22_965, 23_202, 23_443, 23_680)
        assertEquals(listOf(true, false, false, false, false), times.map { guard.accept(previous, it) })
    }

    @Test
    fun separatePressesAllCount() {
        val guard = WheelRepeatGuard()
        // 16:48:13.2, 15.1, 16.8: three presses about two seconds apart.
        assertEquals(listOf(true, true, true), longArrayOf(13_221, 15_151, 16_863).map { guard.accept(previous, it) })
    }

    @Test
    fun anotherKeyIsNeverARepeat() {
        val guard = WheelRepeatGuard()
        assertEquals(true, guard.accept(next, 1_000))
        assertEquals(true, guard.accept(previous, 1_100))
        assertEquals(true, guard.accept(next, 1_200))
    }

    @Test
    fun aPressAfterTheHoldEndsCountsAgain() {
        val guard = WheelRepeatGuard()
        guard.accept(previous, 0); guard.accept(previous, 240); guard.accept(previous, 480)
        assertEquals(true, guard.accept(previous, 1_200))
    }
}
