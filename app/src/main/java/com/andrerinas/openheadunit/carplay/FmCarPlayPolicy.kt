package com.andrerinas.openheadunit.carplay

/**
 * FM beside CarPlay (2.7.2), as plain decisions so they can be tested; [FmWithCarPlay] carries them out.
 *
 * The tuner feeds the car's speakers directly, so music comes from FM or CarPlay, never both. While the
 * driver has FM on, the iPhone's music is paused and FM is put back after a call, Siri or a stray audio
 * claim. Music the driver starts on the iPhone, or another source chosen on the unit, ends FM.
 */
class FmCarPlayPolicy {
    enum class Action { NONE, PAUSE_IPHONE, RESTORE_FM }

    /** The driver's choice is FM, even while a call or Siri has the speakers. */
    var fmWanted = false
        private set
    private var settleUntil = 0L
    /** The unit can still report the radio for a moment after it was switched off. */
    private var ignoreRadioUntil = 0L
    private var lastPause = NEVER
    private var restores = 0
    private var lostSince = NEVER

    /** Every [TICK_MS]. [source] is the unit's audio source; null when unreadable. */
    fun tick(now: Long, source: Int?, iphonePlaying: Boolean, voice: Boolean): Action {
        if (source == null) return Action.NONE
        if (source == SOURCE_RADIO) {
            lostSince = NEVER
            if (now < ignoreRadioUntil) return Action.NONE
            if (!fmWanted) {
                fmWanted = true
                restores = 0
                settleUntil = now + SETTLE_MS
            }
            // One play/pause press at most every few seconds: the iPhone reports its state late.
            if (iphonePlaying && !voice && now < settleUntil && now - lastPause >= PAUSE_GAP_MS) {
                lastPause = now
                return Action.PAUSE_IPHONE
            }
            if (now >= settleUntil) restores = 0
            return Action.NONE
        }
        if (!fmWanted) return Action.NONE
        if (source != SOURCE_ANDROID) {
            fmWanted = false
            return Action.NONE
        }
        if (voice) {
            lostSince = NEVER
            settleUntil = now + SETTLE_MS
            return Action.NONE
        }
        // Music after FM had settled was started by the driver: CarPlay has the speakers now.
        if (iphonePlaying && now >= settleUntil) {
            fmWanted = false
            return Action.NONE
        }
        if (lostSince == NEVER) lostSince = now
        if (now - lostSince < RESTORE_DELAY_MS) return Action.NONE
        if (restores >= MAX_RESTORES) {
            fmWanted = false
            return Action.NONE
        }
        restores++
        lostSince = NEVER
        settleUntil = now + SETTLE_MS
        return Action.RESTORE_FM
    }

    /** The driver switched the radio off. */
    fun radioStopped(now: Long) {
        fmWanted = false
        ignoreRadioUntil = now + STOP_GRACE_MS
    }

    companion object {
        const val TICK_MS = 500L
        const val SOURCE_ANDROID = 0
        const val SOURCE_RADIO = 1
        const val SETTLE_MS = 8_000L
        const val PAUSE_GAP_MS = 3_000L
        const val RESTORE_DELAY_MS = 1_000L
        const val MAX_RESTORES = 3
        const val STOP_GRACE_MS = 3_000L
        private const val NEVER = Long.MIN_VALUE / 2
    }
}
