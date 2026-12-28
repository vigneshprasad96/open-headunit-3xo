package com.shilapi.xcertplay.iap2.trace

/**
 * Open Headunit 3XO (2.7.3): the song and route updates arrive several times a second for a whole drive.
 * Written out in full they filled the drive log and pushed out the drive's start, where the connection
 * problems are. The first few of each kind keep their details; after that only the first line is kept,
 * once in every [EVERY]. Every other message is always written in full.
 */
class RepeatedFrameTrace {
    private val seen = HashMap<Int, Int>()

    /** What to log for this frame, or null for nothing. [full] is only built when needed. */
    @Synchronized
    fun reduce(messageId: Int, full: () -> String): String? {
        if (messageId !in REPEATED) return full()
        val count = (seen[messageId] ?: 0) + 1
        seen[messageId] = count
        return when {
            count <= IN_FULL -> full()
            count % EVERY == 0 -> full().substringBefore('\n') + " (number $count; details left out)"
            else -> null
        }
    }

    companion object {
        /** NowPlayingUpdate, RouteGuidanceUpdate, RouteGuidanceManeuverUpdate. */
        val REPEATED = setOf(0x5001, 0x5201, 0x5202)
        const val IN_FULL = 3
        const val EVERY = 100
    }
}
