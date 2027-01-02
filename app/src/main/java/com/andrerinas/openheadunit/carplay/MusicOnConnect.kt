package com.andrerinas.openheadunit.carplay

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.andrerinas.openheadunit.utils.AppLog
import com.shilapi.xcertplay.OpenHeadunitBridge

/** Presses Play on the iPhone when CarPlay connects and no music starts; see [MusicOnConnectPolicy]. Main thread. */
object MusicOnConnect {
    private const val PREFS = "carplay_music_start"
    private const val KEY_ENABLED = "play_on_connect"

    private val main = Handler(Looper.getMainLooper())
    private var policy: MusicOnConnectPolicy? = null
    private var running = false
    private var joinedAt = 0L
    private var lastEnd: Long? = null
    private var lastPlaying: Long? = null
    /** The last connection went while Play could still have been pressed for it. */
    private var unfinished = false

    fun enabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, value: Boolean) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, value).apply()

    /** The car joined the CarPlay session. */
    fun onJoined(context: Context) {
        if (running) return
        running = true
        joinedAt = SystemClock.elapsedRealtime()
        val on = enabled(context)
        val wanted = MusicOnConnectPolicy.wanted(joinedAt, lastEnd, lastPlaying, unfinished)
        policy = if (on && wanted) MusicOnConnectPolicy(joinedAt) else null
        lastPlaying = null
        AppLog.i("Music on connect: ${if (policy != null) "watching" else "not starting music"} " +
            "(setting=$on, first connection or music played before=$wanted, the last one was cut short=$unfinished)")
        unfinished = false
        main.post(tick)
    }

    /** The car left the session (may be called again). */
    fun onLeft() {
        if (!running) return
        running = false
        main.removeCallbacks(tick)
        unfinished = policy?.done == false
        policy = null
        lastEnd = SystemClock.elapsedRealtime()
        if (unfinished) AppLog.i("Music on connect: CarPlay went after ${SystemClock.elapsedRealtime() - joinedAt} ms, " +
            "before the music was settled; the next connection starts it")
    }

    /** The wheel's play/pause went to the iPhone. */
    fun onDriverPlayPause() {
        policy?.driverPressed()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val now = SystemClock.elapsedRealtime()
            val playing = OpenHeadunitBridge.nowPlaying()?.playing == true
            if (playing) lastPlaying = now
            policy?.let { p ->
                val radio = FmWithCarPlay.fmPlaying()
                val voice = OpenHeadunitBridge.inCall() || OpenHeadunitBridge.priorityVoice()
                val action = p.tick(now, playing, radio, voice)
                if (action == MusicOnConnectPolicy.Action.PLAY) {
                    AppLog.i("Music on connect: no music ${now - joinedAt} ms after CarPlay joined; " +
                        "pressing Play (press ${p.presses}, sent=${OpenHeadunitBridge.play()})")
                }
                if (p.done) {
                    AppLog.i("Music on connect: finished after ${now - joinedAt} ms " +
                        "(playing=$playing radio=$radio presses=${p.presses})")
                    policy = null
                }
            }
            main.postDelayed(this, MusicOnConnectPolicy.TICK_MS)
        }
    }
}
