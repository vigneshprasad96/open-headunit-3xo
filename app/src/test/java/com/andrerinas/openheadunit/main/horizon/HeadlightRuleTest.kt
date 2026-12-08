package com.andrerinas.openheadunit.main.horizon

import com.andrerinas.openheadunit.carplay.console.ConsoleProbes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeadlightRuleTest {
    @Test fun parsesTopwayMessages() {
        assertEquals(HeadlightRule.Source.Tw(0x10A, -1, "arg1"), HeadlightRule.parseSource("tw:0x10a:arg1"))
        assertEquals(HeadlightRule.Source.Tw(266, 16, "byte3"), HeadlightRule.parseSource("tw:266:16:byte3"))
        assertNull(HeadlightRule.parseSource("tw:0x10a:obj"))
        assertNull(HeadlightRule.parseSource("tw:0x1ffff:arg1"))
    }

    @Test fun parsesFilesAndSettings() {
        assertEquals(HeadlightRule.Source.FileValue("/sys/class/tw/ill"), HeadlightRule.parseSource("file:/sys/class/tw/ill"))
        assertEquals(HeadlightRule.Source.Setting("global", "tw_ill"), HeadlightRule.parseSource("setting:global.tw_ill"))
        assertNull(HeadlightRule.parseSource("setting:other.x"))
        assertNull(HeadlightRule.parseSource("file:relative"))
    }

    @Test fun maskAndOnDecide() {
        val rule = HeadlightRule(HeadlightRule.Source.Tw(1, -1, "arg1"), mask = 0x04, on = 0x04)
        assertEquals(true, rule.headlightsOn(0x0F))
        assertEquals(false, rule.headlightsOn(0x0B))
        assertEquals("tw:0x1:-1:arg1 mask=0x4 on=4", rule.describe())
    }

    @Test fun readsValues() {
        assertEquals(200, HeadlightRule.twValue("byte1", 0, 0, byteArrayOf(1, 200.toByte())))
        assertEquals(7, HeadlightRule.twValue("arg2", 1, 7, null))
        assertEquals(1, HeadlightRule.firstNumber("ill: 1\n"))
    }

    @Test fun consoleIdRanges() {
        assertEquals(listOf<Short>(0x101, 0x102, 0x103, 513), ConsoleProbes.parseIds("0x101-0x103, 513")!!.toList())
        assertNull(ConsoleProbes.parseIds("0x0-0xffff"))
        assertNull(ConsoleProbes.parseIds("x"))
    }
}
