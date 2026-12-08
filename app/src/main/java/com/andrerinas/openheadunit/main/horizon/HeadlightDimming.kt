package com.andrerinas.openheadunit.main.horizon

/**
 * Headlights from the screen's dimming, as pure logic.
 *
 * The 3XO has no `car_mode` setting, but it dims the screen when the headlights go on and brightens it
 * when they go off (the driver, 2026-12-08). Each brightness source the app can read (Android's
 * brightness setting, the backlight driver's files) is fed here. A clear, lasting step down means the
 * headlights came on; a clear step up means they went off. The two levels are learned per source and
 * kept, so the next app start can tell from the level alone, before any step.
 *
 * A step must be at least [MIN_STEP_FRACTION] of the brighter level and last [HOLD_MS], so the
 * Allwinner's content-adaptive backlight (persist.display.smart_backlight) flickering with the picture
 * is not read as headlights. A brightness change by hand looks the same as the headlights; that is the
 * price of having no headlight wire.
 */
class HeadlightDimming(learned: Map<String, Pair<Int, Int>> = emptyMap()) {

    /** A source's day (headlights off) and night (headlights on) levels, night below day. */
    data class Levels(val day: Int, val night: Int)

    /** What a step said: the headlights' new state and the step that showed it. */
    data class Step(val source: String, val from: Int, val to: Int, val headlightsOn: Boolean)

    private class Source(var settled: Int? = null, var pending: Int? = null, var pendingSinceMs: Long = 0L)

    private val sources = HashMap<String, Source>()
    private val levels = HashMap<String, Levels>().apply {
        learned.forEach { (name, pair) -> if (pair.second < pair.first) put(name, Levels(pair.first, pair.second)) }
    }

    /** The learned levels, to keep across app starts. */
    fun learnedLevels(): Map<String, Levels> = HashMap(levels)

    /**
     * One reading of [source] at [nowMs]. Returns the step when this reading completes one (the level
     * moved clearly and has held for [HOLD_MS]), else null.
     */
    fun onLevel(source: String, level: Int, nowMs: Long): Step? {
        val s = sources.getOrPut(source) { Source() }
        val settled = s.settled
        if (settled == null) { s.settled = level; return null }
        if (level == settled) { s.pending = null; return null }
        if (s.pending != level) { s.pending = level; s.pendingSinceMs = nowMs; if (HOLD_MS > 0) return null }
        if (nowMs - s.pendingSinceMs < HOLD_MS) return null
        s.settled = level
        s.pending = null
        val high = maxOf(settled, level)
        if (high <= 0 || (high - minOf(settled, level)).toDouble() / high < MIN_STEP_FRACTION) return null
        val on = level < settled
        levels[source] = if (on) Levels(day = settled, night = level) else Levels(day = level, night = settled)
        return Step(source, settled, level, on)
    }

    /** Headlights from a level alone, by the learned levels of [source]: null when none are learned. */
    fun classify(source: String, level: Int): Boolean? {
        val l = levels[source] ?: return null
        return Math.abs(level - l.night) < Math.abs(level - l.day)
    }

    /** The level [source] has settled on, null before its first reading. */
    fun settled(source: String): Int? = sources[source]?.settled

    companion object {
        const val MIN_STEP_FRACTION = 0.15
        const val HOLD_MS = 3_000L
    }
}
