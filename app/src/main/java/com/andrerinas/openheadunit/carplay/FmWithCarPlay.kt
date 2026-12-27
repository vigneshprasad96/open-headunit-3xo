package com.andrerinas.openheadunit.carplay

import android.content.Context
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.andrerinas.openheadunit.connection.carkey.topway.TopwayAudioNavi
import com.andrerinas.openheadunit.connection.carkey.topway.TopwayRadio
import com.andrerinas.openheadunit.connection.carkey.topway.TwUtilChannel
import com.andrerinas.openheadunit.utils.AppLog
import com.shilapi.xcertplay.OpenHeadunitBridge
import java.io.File

/**
 * Lets the car's FM play while CarPlay stays connected and on screen; see [FmCarPlayPolicy].
 * Spoken directions keep TopWay's navigation flag while FM plays, so the unit itself mixes them over it.
 */
object FmWithCarPlay {
    private const val PREFS = "carplay_fm"
    private const val KEY_ENABLED = "fm_with_carplay"
    private const val SOURCE_FILE = "/sys/class/tw/misc/source"

    private val main = Handler(Looper.getMainLooper())
    private val radioListener: () -> Unit = {}
    private var policy = FmCarPlayPolicy()
    private var app: Context? = null
    private var running = false

    fun enabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, value: Boolean) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, value).apply()

    /** The unit's audio source now; null when unreadable. */
    fun unitSource(): Int? = runCatching { File(SOURCE_FILE).readText().trim().toIntOrNull() }.getOrNull()

    fun fmPlaying(): Boolean = unitSource() == FmCarPlayPolicy.SOURCE_RADIO

    /** Main thread, with the CarPlay connection. */
    fun onSessionChanged(context: Context, active: Boolean) {
        if (active == running || !TwUtilChannel.available) return
        val ctx = context.applicationContext
        if (active && !enabled(ctx)) return
        app = ctx
        running = active
        if (active) {
            policy = FmCarPlayPolicy()
            TopwayRadio.get(ctx).attach(this, radioListener)
            main.post(tick)
            AppLog.i("FM with CarPlay: watching (unit source=${unitSource() ?: "unreadable"})")
        } else {
            main.removeCallbacks(tick)
            TopwayRadio.get(ctx).detach(this, radioListener)
            AppLog.i("FM with CarPlay: stopped (FM wanted=${policy.fmWanted})")
        }
    }

    /** The driver switched the radio off in this app. */
    fun onRadioStopped() = policy.radioStopped(SystemClock.elapsedRealtime())

    /** A track for spoken directions, before it plays: true when the unit mixes it over FM itself. */
    fun keepPromptOverRadio(track: AudioTrack): Boolean {
        if (!running || !fmPlaying()) return false
        val on = TopwayAudioNavi.mixOverRadio(track)
        AppLog.i("FM with CarPlay: a spoken prompt while FM plays (mixed over FM by the unit=$on)")
        return on
    }

    private val tick = object : Runnable {
        override fun run() {
            val ctx = app ?: return
            if (!running) return
            val wanted = policy.fmWanted
            val source = unitSource()
            val playing = OpenHeadunitBridge.nowPlaying()?.playing == true
            val voice = OpenHeadunitBridge.inCall() || OpenHeadunitBridge.priorityVoice()
            val action = policy.tick(SystemClock.elapsedRealtime(), source, playing, voice)
            if (action != FmCarPlayPolicy.Action.NONE || wanted != policy.fmWanted) {
                AppLog.i("FM with CarPlay: $action (source=$source iPhone playing=$playing voice=$voice " +
                    "FM wanted=${policy.fmWanted})")
            }
            when (action) {
                FmCarPlayPolicy.Action.PAUSE_IPHONE -> OpenHeadunitBridge.playPause()
                FmCarPlayPolicy.Action.RESTORE_FM -> TopwayRadio.get(ctx).playInBackground()
                FmCarPlayPolicy.Action.NONE -> Unit
            }
            main.postDelayed(this, FmCarPlayPolicy.TICK_MS)
        }
    }
}
