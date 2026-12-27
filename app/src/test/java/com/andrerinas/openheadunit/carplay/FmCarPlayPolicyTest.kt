package com.andrerinas.openheadunit.carplay

import com.andrerinas.openheadunit.carplay.FmCarPlayPolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FmCarPlayPolicyTest {
    private val p = FmCarPlayPolicy()
    private var now = 0L

    /** Ticks for [ms]; the actions other than NONE. */
    private fun run(ms: Long, source: Int?, playing: Boolean = false, voice: Boolean = false): List<Action> {
        val out = ArrayList<Action>()
        val end = now + ms
        while (now < end) {
            p.tick(now, source, playing, voice).takeIf { it != Action.NONE }?.let(out::add)
            now += FmCarPlayPolicy.TICK_MS
        }
        return out
    }

    @Test fun fmPausesTheIphoneOnceAndPlaysOn() {
        assertEquals(listOf(Action.PAUSE_IPHONE), run(2_500, 1, playing = true))
        assertEquals(emptyList<Action>(), run(60_000, 1))
        assertTrue(p.fmWanted)
    }

    @Test fun nothingHappensWithoutFm() {
        assertEquals(emptyList<Action>(), run(60_000, 0, playing = true))
        assertFalse(p.fmWanted)
    }

    @Test fun fmComesBackAfterACall() {
        run(20_000, 1)
        assertEquals(emptyList<Action>(), run(120_000, 0, voice = true))
        assertEquals(listOf(Action.RESTORE_FM), run(1_500, 0))
        assertTrue(p.fmWanted)
    }

    @Test fun musicTheDriverStartsEndsFm() {
        run(20_000, 1)
        assertEquals(emptyList<Action>(), run(10_000, 0, playing = true))
        assertFalse(p.fmWanted)
    }

    @Test fun musicStartingByItselfAsFmComesOnDoesNotWin() {
        run(1_000, 1)
        assertEquals(Action.RESTORE_FM, run(2_000, 0, playing = true).first())
        assertEquals(listOf(Action.PAUSE_IPHONE), run(1_000, 1, playing = true))
    }

    @Test fun anotherUnitSourceOrRadioOffEndsFm() {
        run(20_000, 1)
        run(1_000, 8)
        assertFalse(p.fmWanted)
        run(20_000, 1)
        p.radioStopped(now)
        assertEquals(emptyList<Action>(), run(1_500, 1))
        assertEquals(emptyList<Action>(), run(10_000, 0))
    }

    @Test fun aUnitThatKeepsRefusingFmIsLeftAlone() {
        run(20_000, 1)
        assertEquals(3, run(60_000, 0).size)
        assertFalse(p.fmWanted)
    }

    @Test fun anUnreadableSourceDoesNothing() {
        assertEquals(emptyList<Action>(), run(10_000, null, playing = true))
    }
}
