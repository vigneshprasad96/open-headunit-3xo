package com.andrerinas.openheadunit.carplay

import com.andrerinas.openheadunit.carplay.AndroidAutoSearchHold.Companion.CONNECT_MS
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidAutoSearchHoldTest {
    private val hold = AndroidAutoSearchHold()

    @Test fun withoutCarPlayTheSearchRuns() {
        assertFalse(hold.held(0))
        assertFalse(hold.held(500_000))
    }

    /** The start of 2027-01-02 16:45: five attempts, seconds apart, then an hour of CarPlay. */
    @Test fun waitsThroughRetriesAndTheWholeSession() {
        var t = 1_000_000L
        for (length in listOf(21_000L, 26_000L, 24_000L, 40_000L)) {
            hold.connection(t, true)
            assertTrue(hold.held(t + 1))
            t += length
            hold.connection(t, false)
            assertTrue("between two attempts", hold.held(t + 4_000))
            t += 5_000
        }
        hold.connection(t, true)
        hold.projection(t + 6_000, true)
        assertTrue(hold.held(t + 65 * 60_000L))
    }

    @Test fun goesOnSoonAfterCarPlayEnds() {
        hold.connection(0, true)
        hold.projection(10_000, true)
        hold.projection(4_000_000, false)
        hold.connection(4_000_000, false)
        assertTrue("the iPhone may come straight back", hold.held(4_010_000))
        assertFalse(hold.held(4_000_000 + AndroidAutoSearchHold.RETRY_GAP_MS))
    }

    @Test fun carPlayRetryingWithoutAnIphoneDoesNotBlockAndroidAuto() {
        var t = 0L
        while (t < 600_000) {
            hold.connection(t, true)
            if (t > CONNECT_MS) assertFalse("at $t ms", hold.held(t + 1))
            hold.connection(t + 50_000, false)
            t += 55_000
        }
    }

    @Test fun aLaterConnectionGetsTheFullTimeAgain() {
        hold.connection(0, true)
        hold.connection(CONNECT_MS + 10_000, false)
        hold.connection(CONNECT_MS + 100_000, true)
        assertTrue(hold.held(CONNECT_MS + 110_000))
    }

    @Test fun aDropoutGetsTheFullTimeToComeBack() {
        hold.connection(0, true)
        hold.projection(5_000, true)
        hold.projection(3_600_000, false)
        assertTrue(hold.held(3_600_000 + CONNECT_MS - 1))
        assertFalse(hold.held(3_600_000 + CONNECT_MS))
    }

    @Test fun aRepeatedEventChangesNothing() {
        hold.connection(0, true)
        hold.connection(170_000, true)
        assertFalse(hold.held(CONNECT_MS))
        hold.projection(200_000, false)
        assertFalse(hold.held(200_001))
    }
}
