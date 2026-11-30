package com.andrerinas.openheadunit.carplay

import com.andrerinas.openheadunit.carplay.WirelessCheck.Answer
import com.andrerinas.openheadunit.carplay.WirelessCheck.Verdict
import org.junit.Assert.assertEquals
import org.junit.Test

/** The check's last line must say which Bluetooth works, or that only the cable does. */
class WirelessCheckVerdictTest {

    private fun verdict(android: Answer, module: Answer, essentialFail: Boolean = false, essentialWarn: Boolean = false) =
        WirelessCheck.verdictOf(essentialFail, essentialWarn, android, module)

    @Test
    fun `a missing essential decides alone`() {
        assertEquals(Verdict.ESSENTIAL_MISSING, verdict(Answer.WORKS, Answer.WORKS, essentialFail = true))
    }

    @Test
    fun `one route answering is enough`() {
        assertEquals(Verdict.ROUTE, verdict(Answer.WORKS, Answer.NO))
        assertEquals(Verdict.ROUTE, verdict(Answer.UNKNOWN, Answer.WORKS))
        assertEquals(Verdict.ROUTE_WITH_TODO, verdict(Answer.WORKS, Answer.UNKNOWN, essentialWarn = true))
        assertEquals(Verdict.BOTH_ROUTES, verdict(Answer.WORKS, Answer.WORKS))
    }

    @Test
    fun `both routes ruled out is USB only`() {
        assertEquals(Verdict.USB_ONLY, verdict(Answer.NO, Answer.NO))
        assertEquals(WirelessCheck.Level.FAIL, Verdict.USB_ONLY.level)
    }

    @Test
    fun `one route ruled out points at the other`() {
        // The car's Bluetooth has no service for apps and the iPhone is not paired with Android's yet.
        assertEquals(Verdict.ONLY_ANDROID_LEFT, verdict(Answer.UNKNOWN, Answer.NO))
        assertEquals(Verdict.ONLY_MODULE_LEFT, verdict(Answer.NO, Answer.UNKNOWN))
        assertEquals(Verdict.UNPROVEN, verdict(Answer.UNKNOWN, Answer.UNKNOWN))
    }
}
