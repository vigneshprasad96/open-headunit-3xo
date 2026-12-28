package com.andrerinas.openheadunit.carplay

import com.shilapi.xcertplay.iap2.trace.RepeatedFrameTrace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RepeatedFrameTraceTest {
    private val full = { "head\n  body" }

    @Test fun connectionMessagesAreAlwaysWhole() {
        val trace = RepeatedFrameTrace()
        repeat(500) { assertEquals("head\n  body", trace.reduce(0x5703, full)) }
    }

    @Test fun songAndRouteUpdatesThinOut() {
        for (id in RepeatedFrameTrace.REPEATED) {
            val trace = RepeatedFrameTrace()
            repeat(3) { assertEquals("head\n  body", trace.reduce(id, full)) }
            repeat(96) { assertNull(trace.reduce(id, full)) }
            assertEquals("head (number 100; details left out)", trace.reduce(id, full))
            assertNull(trace.reduce(id, full))
        }
    }
}
