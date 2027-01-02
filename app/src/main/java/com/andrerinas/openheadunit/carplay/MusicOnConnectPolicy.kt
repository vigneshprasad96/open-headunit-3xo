package com.andrerinas.openheadunit.carplay

/**
 * Starting the iPhone's music when CarPlay connects (2.7.4), as plain decisions so they can be tested;
 * [MusicOnConnect] carries them out.
 *
 * CarPlay leaves it to the iPhone whether music goes on, and in 3 of 9 logged starts nothing played by
 * itself. The press is CarPlay's own Play, not the play/pause toggle, so it can never pause music. It is
 * watched past the moment the car's Bluetooth link is dropped (3 to 5 s in), which can stop music again.
 */
class MusicOnConnectPolicy(private val joinedAt: Long) {
    enum class Action { NONE, PLAY }

    /** Nothing more will be pressed for this connection. */
    var done = false
        private set
    var presses = 0
        private set
    private var lastPress = NEVER
    private var playingSince = NEVER

    /** Every [TICK_MS]. [radio]: the unit plays FM. [voice]: a call or Siri has the speakers. */
    fun tick(now: Long, playing: Boolean, radio: Boolean, voice: Boolean): Action {
        if (done) return Action.NONE
        // The driver listens to the radio, or the iPhone has had its chance.
        if (radio || now - joinedAt >= GIVE_UP_MS) {
            done = true
            return Action.NONE
        }
        if (playing) {
            if (playingSince == NEVER) playingSince = now
            if (now - joinedAt >= SETTLED_MS && now - playingSince >= STEADY_MS) done = true
            return Action.NONE
        }
        playingSince = NEVER
        if (voice || now - joinedAt < FIRST_PRESS_MS || now - lastPress < PRESS_GAP_MS) return Action.NONE
        if (presses >= MAX_PRESSES) {
            done = true
            return Action.NONE
        }
        presses++
        lastPress = now
        return Action.PLAY
    }

    /** The driver used the play/pause button: their choice stands. */
    fun driverPressed() {
        done = true
    }

    companion object {
        const val TICK_MS = 500L
        const val FIRST_PRESS_MS = 1_500L
        const val PRESS_GAP_MS = 4_000L
        const val MAX_PRESSES = 3
        const val SETTLED_MS = 8_000L
        const val STEADY_MS = 3_000L
        const val GIVE_UP_MS = 45_000L
        /** A connection back within this long is the same drive: music that was paused stays paused. */
        const val SAME_DRIVE_MS = 15 * 60_000L
        /** The iPhone can report a pause just before the connection goes. */
        const val PLAYED_UNTIL_END_MS = 10_000L
        private const val NEVER = Long.MIN_VALUE / 2

        /**
         * Whether a connection made at [now] should start music: always on the first one after the unit
         * starts ([lastEnd] null); after a short dropout only when music played until it, or when the
         * connection before went before its own start of the music was settled ([unfinished], 2.8.3: on
         * 2027-01-02 a connection of 10 s used up the drive's only start, and the next hour stayed silent).
         */
        fun wanted(now: Long, lastEnd: Long?, lastPlaying: Long?, unfinished: Boolean = false): Boolean {
            if (unfinished || lastEnd == null || now - lastEnd > SAME_DRIVE_MS) return true
            return lastPlaying != null && lastEnd - lastPlaying <= PLAYED_UNTIL_END_MS
        }
    }
}
