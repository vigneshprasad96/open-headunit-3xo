package com.andrerinas.openheadunit.carplay

import com.andrerinas.openheadunit.carplay.MusicOnConnectPolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicOnConnectPolicyTest {
    private val p = MusicOnConnectPolicy(joinedAt = 0L)
    private var now = 0L

    /** Ticks until [until]; the times Play was pressed. */
    private fun run(until: Long, playing: Boolean = false, radio: Boolean = false, voice: Boolean = false): List<Long> {
        val out = ArrayList<Long>()
        while (now < until) {
            if (p.tick(now, playing, radio, voice) == Action.PLAY) out.add(now)
            now += MusicOnConnectPolicy.TICK_MS
        }
        return out
    }

    @Test fun silenceGetsOnePlayAndStopsOnceMusicPlays() {
        assertEquals(listOf(1_500L), run(2_500))
        assertEquals(emptyList<Long>(), run(12_000, playing = true))
        assertTrue(p.done)
        assertEquals("a later pause is the driver's", emptyList<Long>(), run(60_000))
    }

    @Test fun musicThatStartsByItselfIsLeftAlone() {
        assertEquals(emptyList<Long>(), run(1_000))
        assertEquals(emptyList<Long>(), run(20_000, playing = true))
        assertEquals(0, p.presses)
    }

    @Test fun musicStoppedByTheBluetoothDropIsStartedAgain() {
        run(4_500, playing = true)
        assertFalse(p.done)
        assertEquals(listOf(4_500L), run(5_500))
        run(12_000, playing = true)
        assertTrue(p.done)
    }

    @Test fun givesUpAfterThreePresses() {
        assertEquals(listOf(1_500L, 5_500L, 9_500L), run(60_000))
        assertTrue(p.done)
    }

    @Test fun theRadioStaysOn() {
        assertEquals(emptyList<Long>(), run(1_000, radio = true))
        assertEquals(emptyList<Long>(), run(60_000))
    }

    @Test fun waitsForACallToEnd() {
        assertEquals(emptyList<Long>(), run(20_000, voice = true))
        assertEquals(listOf(20_000L), run(22_000))
    }

    @Test fun aLongCallIsNotFollowedByMusic() {
        run(50_000, voice = true)
        assertEquals(emptyList<Long>(), run(60_000))
    }

    @Test fun theDriversButtonWins() {
        p.driverPressed()
        assertEquals(emptyList<Long>(), run(60_000))
    }

    @Test fun aDropoutKeepsPausedMusicPaused() {
        val w = { now: Long, lastEnd: Long?, lastPlaying: Long? -> MusicOnConnectPolicy.wanted(now, lastEnd, lastPlaying) }
        assertTrue("first connection", w(1_000, null, null))
        assertFalse("paused before the dropout", w(100_000, 80_000, 20_000))
        assertFalse("never played", w(100_000, 80_000, null))
        assertTrue("played until the dropout", w(100_000, 80_000, 78_000))
        assertTrue("a new drive", w(80_000 + MusicOnConnectPolicy.SAME_DRIVE_MS + 1, 80_000, 20_000))
    }

    /** 2027-01-02 16:46: a connection of 10 s, then the one that lasted the drive. */
    @Test fun aConnectionCutShortLeavesTheStartToTheNextOne() {
        run(10_500)
        assertEquals(3, p.presses)
        assertFalse("cut short before it gave up", p.done)
        assertTrue(MusicOnConnectPolicy.wanted(36_000, 10_900, null, unfinished = !p.done))
    }

    @Test fun aSettledConnectionDoesNotStartMusicAgain() {
        run(60_000)
        assertTrue(p.done)
        assertFalse(MusicOnConnectPolicy.wanted(100_000, 80_000, null, unfinished = !p.done))
    }
}
