package com.andrerinas.openheadunit.carplay

/**
 * What the wireless connecting screen says (2.7.3): four steps, and one headline for the step that is
 * stuck. Pure: fed by [ConnectingScreen] with DiPlay's stages, the hotspot's neighbour table and the unit's
 * Wi-Fi log.
 */
class ConnectingSteps {
    enum class Event { STARTING, HOTSPOT_READY, BLUETOOTH, BLUETOOTH_READY, CARPLAY_ACTIVE, FAILED }
    enum class Step { NEXT, NOW, DONE, STUCK }
    enum class Headline { CONNECTING, HOTSPOT_FAILED, NO_IPHONE, NOT_JOINED, PASSWORD_REJECTED, CARPLAY_SLOW }

    /** [steps]: hotspot, Bluetooth, Wi-Fi, CarPlay. */
    data class Model(val headline: Headline, val steps: List<Step>)

    private var hotspot = false
    private var bluetooth = false
    private var joined = false
    private var failed = false
    private var rejected = false
    private var failures = 0
    /** When the step now under way began. */
    private var since = 0L

    fun on(event: Event, now: Long) {
        when (event) {
            Event.STARTING -> if (hotspot || bluetooth || joined || failed || since == 0L) {
                hotspot = false; bluetooth = false; joined = false; failed = false; rejected = false
                since = now
            }
            Event.HOTSPOT_READY -> { hotspot = true; failed = false; since = now }
            Event.BLUETOOTH -> { hotspot = true; failed = false }
            Event.BLUETOOTH_READY -> { hotspot = true; bluetooth = true; failed = false; since = now }
            Event.CARPLAY_ACTIVE -> {
                hotspot = true; bluetooth = true; failed = false; failures = 0
                if (!joined) { joined = true; since = now }
            }
            Event.FAILED -> if (!failed) { failed = true; failures++ }
        }
    }

    /** A phone is on the hotspot. It stays so for the attempt: the neighbour table forgets quiet phones. */
    fun phoneOnWifi(now: Long) {
        if (joined || !hotspot) return
        joined = true
        rejected = false
        if (bluetooth) since = now
    }

    /** The unit refused the iPhone's hotspot password. */
    fun passwordRejected() { if (!joined) rejected = true }

    /** Bluetooth is up and the iPhone is not on the hotspot: the only time the Wi-Fi log is worth reading. */
    val waitingForWifi: Boolean get() = hotspot && bluetooth && !joined && !failed

    fun model(now: Long): Model {
        val waited = now - since
        val slow = if (failures > 0) SLOW_AGAIN_MS else SLOW_MS
        val current = when { !hotspot -> 0; !bluetooth -> 1; !joined -> 2; else -> 3 }
        val headline = when (current) {
            0 -> if (failed) Headline.HOTSPOT_FAILED else Headline.CONNECTING
            1 -> if (failed || waited >= slow) Headline.NO_IPHONE else Headline.CONNECTING
            2 -> when {
                rejected -> Headline.PASSWORD_REJECTED
                failed || waited >= slow -> Headline.NOT_JOINED
                else -> Headline.CONNECTING
            }
            else -> if (failed || waited >= CARPLAY_SLOW_MS) Headline.CARPLAY_SLOW else Headline.CONNECTING
        }
        val done = listOf(hotspot, bluetooth, joined, false)
        return Model(headline, done.mapIndexed { i, ok ->
            when {
                ok -> Step.DONE
                i != current -> Step.NEXT
                headline == Headline.CONNECTING -> Step.NOW
                else -> Step.STUCK
            }
        })
    }

    companion object {
        const val SLOW_MS = 25_000L
        /** After a failed attempt the driver has waited already. */
        const val SLOW_AGAIN_MS = 8_000L
        const val CARPLAY_SLOW_MS = 30_000L

        /** hostapd's own words for a phone whose password does not match; two, as one can be a lost packet. */
        fun rejectedIn(log: String): Boolean =
            log.lineSequence().count { it.contains("POSSIBLE-PSK-MISMATCH") } >= 2
    }
}
