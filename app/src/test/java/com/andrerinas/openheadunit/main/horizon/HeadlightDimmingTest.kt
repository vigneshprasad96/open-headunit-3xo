package com.andrerinas.openheadunit.main.horizon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeadlightDimmingTest {

    /** Feeds [levels] two seconds apart, like the poll, and returns the steps reported. */
    private fun HeadlightDimming.run(source: String, vararg levels: Int, startMs: Long = 0L) =
        levels.toList().mapIndexedNotNull { i, level -> onLevel(source, level, startMs + i * 2_000L) }

    @Test fun lastingDropMeansHeadlightsOn() {
        val steps = HeadlightDimming().run("android", 200, 200, 80, 80, 80)
        assertEquals(listOf(HeadlightDimming.Step("android", 200, 80, true)), steps)
    }

    @Test fun lastingRiseMeansHeadlightsOff() {
        val steps = HeadlightDimming().run("android", 80, 200, 200, 200)
        assertEquals(listOf(HeadlightDimming.Step("android", 80, 200, false)), steps)
    }

    @Test fun shortFlickerIsIgnored() {
        assertEquals(emptyList<HeadlightDimming.Step>(), HeadlightDimming().run("sysfs", 200, 90, 200, 200, 90, 200))
    }

    @Test fun smallChangeIsIgnored() {
        assertEquals(emptyList<HeadlightDimming.Step>(), HeadlightDimming().run("sysfs", 200, 185, 185, 185))
    }

    @Test fun learnedLevelsTellTheStateAtTheNextStart() {
        val first = HeadlightDimming()
        first.run("android", 200, 80, 80, 80)
        val kept = first.learnedLevels().mapValues { it.value.day to it.value.night }
        val next = HeadlightDimming(kept)
        assertEquals(true, next.classify("android", 82))
        assertEquals(false, next.classify("android", 190))
        assertNull(next.classify("other", 80))
    }
}
