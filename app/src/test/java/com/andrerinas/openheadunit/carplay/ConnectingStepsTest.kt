package com.andrerinas.openheadunit.carplay

import com.andrerinas.openheadunit.carplay.ConnectingSteps.Event.*
import com.andrerinas.openheadunit.carplay.ConnectingSteps.Headline
import com.andrerinas.openheadunit.carplay.ConnectingSteps.Step.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectingStepsTest {
    private val steps = ConnectingSteps()

    private fun toWifi(at: Long = 5_000) {
        steps.on(STARTING, at - 4_000); steps.on(HOTSPOT_READY, at - 1_000)
        steps.on(BLUETOOTH, at - 500); steps.on(BLUETOOTH_READY, at)
    }

    private fun check(now: Long, headline: Headline, vararg expected: ConnectingSteps.Step) =
        assertEquals(ConnectingSteps.Model(headline, expected.toList()), steps.model(now))

    @Test fun aGoodStartNeverComplains() {
        steps.on(STARTING, 1_000)
        check(1_500, Headline.CONNECTING, NOW, NEXT, NEXT, NEXT)
        steps.on(HOTSPOT_READY, 5_000)
        check(5_100, Headline.CONNECTING, DONE, NOW, NEXT, NEXT)
        steps.on(BLUETOOTH_READY, 5_500)
        check(6_000, Headline.CONNECTING, DONE, DONE, NOW, NEXT)
        steps.phoneOnWifi(9_000)
        check(9_100, Headline.CONNECTING, DONE, DONE, DONE, NOW)
    }

    @Test fun aPhoneThatDoesNotJoinIsNamed() {
        toWifi()
        check(29_999, Headline.CONNECTING, DONE, DONE, NOW, NEXT)
        check(30_000, Headline.NOT_JOINED, DONE, DONE, STUCK, NEXT)
        steps.phoneOnWifi(40_000)
        check(40_001, Headline.CONNECTING, DONE, DONE, DONE, NOW)
        check(70_000, Headline.CARPLAY_SLOW, DONE, DONE, DONE, STUCK)
    }

    @Test fun aRejectedPasswordIsNamedUntilThePhoneJoins() {
        toWifi()
        steps.passwordRejected()
        check(6_000, Headline.PASSWORD_REJECTED, DONE, DONE, STUCK, NEXT)
        steps.phoneOnWifi(7_000)
        steps.passwordRejected()
        check(7_100, Headline.CONNECTING, DONE, DONE, DONE, NOW)
    }

    @Test fun failuresNameTheStepTheyHappenedAt() {
        steps.on(STARTING, 1_000); steps.on(FAILED, 2_000)
        check(2_000, Headline.HOTSPOT_FAILED, STUCK, NEXT, NEXT, NEXT)
        steps.on(STARTING, 3_000); steps.on(HOTSPOT_READY, 4_000); steps.on(FAILED, 5_000)
        check(5_000, Headline.NO_IPHONE, DONE, STUCK, NEXT, NEXT)
    }

    @Test fun aRetryStartsOverAndSpeaksUpSooner() {
        toWifi(); steps.on(FAILED, 125_000)
        check(125_000, Headline.NOT_JOINED, DONE, DONE, STUCK, NEXT)
        assertFalse(steps.waitingForWifi)
        toWifi(134_000)
        check(134_000, Headline.CONNECTING, DONE, DONE, NOW, NEXT)
        assertTrue(steps.waitingForWifi)
        check(142_000, Headline.NOT_JOINED, DONE, DONE, STUCK, NEXT)
    }

    @Test fun oneMismatchIsNotEnough() {
        val line = "I/hostapd ( 1): wlan0: AP-STA-POSSIBLE-PSK-MISMATCH 02:00:00:00:00:01"
        assertFalse(ConnectingSteps.rejectedIn(line))
        assertTrue(ConnectingSteps.rejectedIn("$line\n$line"))
        assertFalse(ConnectingSteps.rejectedIn("I/hostapd: deauthenticated due to local deauth request\n".repeat(5)))
    }
}
