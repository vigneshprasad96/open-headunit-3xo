package com.andrerinas.openheadunit.carplay

/**
 * When the search for an Android Auto phone waits for CarPlay (2.8.3), as plain decisions so they can be tested.
 *
 * The search probes all 253 addresses of the car hotspot every 13 s. In the logs of 2027-01-02 it did so for
 * the whole of every CarPlay drive, over the Wi-Fi CarPlay itself uses. While the iPhone projects nothing else
 * can connect, so it waits. While CarPlay only tries to connect it waits too, but for [CONNECT_MS] at most:
 * CarPlay keeps retrying with no iPhone near, and an Android phone must still be found then.
 */
class AndroidAutoSearchHold {
    private var running = false
    private var projecting = false
    private var connectingSince: Long? = null
    private var stoppedAt = 0L

    /** A CarPlay connection began or ended; retries do this again and again. */
    @Synchronized fun connection(now: Long, on: Boolean) {
        if (on == running) return
        if (on) {
            if (connectingSince == null || now - stoppedAt >= RETRY_GAP_MS) connectingSince = now
        } else {
            stoppedAt = now
        }
        running = on
    }

    /** The car joined the session, or left it. */
    @Synchronized fun projection(now: Long, on: Boolean) {
        // After a dropout the iPhone gets the full time to come back.
        if (projecting && !on) connectingSince = now
        projecting = on
    }

    @Synchronized fun held(now: Long): Boolean {
        if (projecting) return true
        val since = connectingSince ?: return false
        return now - since < CONNECT_MS && (running || now - stoppedAt < RETRY_GAP_MS)
    }

    companion object {
        const val CONNECT_MS = 3 * 60_000L
        /** CarPlay's own retries are 4 to 7 s apart. */
        const val RETRY_GAP_MS = 30_000L
    }
}
