package com.andrerinas.openheadunit.main.horizon

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.andrerinas.openheadunit.utils.AppLog
import java.util.Calendar

/**
 * Day or dusk for the Horizon home: dusk while the car's headlights are on.
 *
 * Head units like this one pass the car's ILL+ (headlight) wire to Android as Settings.System
 * `car_mode` (0 = off, 1 = on); the app's CAR_SIGNAL night mode reads the same key. The 3XO has no such
 * key (2026-12-03), but dims its screen with the headlights, which [HeadlightSensor] reads (2.5.3).
 * Until either has said anything, the clock decides (dusk 18:00-06:30).
 */
object HorizonLook {
    private const val KEY = "car_mode"
    private const val DUSK_FROM_MIN = 18 * 60
    private const val DUSK_UNTIL_MIN = 6 * 60 + 30

    /** The headlight signal: true on, false off, null when the unit does not report it. */
    fun headlights(context: Context): Boolean? = runCatching {
        Settings.System.getInt(context.contentResolver, KEY)
    }.getOrNull()?.let { it != 0 }

    /** Tests and previews: day or dusk regardless of headlights and clock; null in the car. */
    @Volatile var forceNight: Boolean? = null

    fun night(context: Context): Boolean = forceNight ?: headlights(context) ?: HeadlightSensor.headlightsOn ?: run {
        val now = Calendar.getInstance()
        val minute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        minute >= DUSK_FROM_MIN || minute < DUSK_UNTIL_MIN
    }

    /** Calls [onChange] on the main thread when the headlight signal changes, and once a minute for the clock fallback. */
    class Watcher(private val context: Context, private val onChange: (Boolean) -> Unit) {
        private val main = Handler(Looper.getMainLooper())
        private var last: Boolean? = null
        private val observer = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) = check()
        }
        private val sensorListener: () -> Unit = { check() }
        private val tick = object : Runnable {
            override fun run() { check(); main.postDelayed(this, 60_000L) }
        }

        fun start() {
            runCatching { context.contentResolver.registerContentObserver(Settings.System.getUriFor(KEY), false, observer) }
            HeadlightSensor.addListener(sensorListener)
            val dimming = HeadlightSensor.headlightsOn?.let { if (it) "on (screen dimmed)" else "off (screen bright)" }
            AppLog.i("HorizonLook: headlight signal ${headlights(context)?.let { if (it) "on" else "off" }
                ?: dimming ?: "not known yet (clock decides)"}")
            check()
            main.postDelayed(tick, 60_000L)
        }

        fun stop() {
            runCatching { context.contentResolver.unregisterContentObserver(observer) }
            HeadlightSensor.removeListener(sensorListener)
            main.removeCallbacks(tick)
        }

        private fun check() {
            val night = night(context)
            if (night == last) return
            if (last != null) AppLog.i("HorizonLook: now ${if (night) "dusk" else "day"} " +
                "(headlight signal=${headlights(context)}, screen dimmed=${HeadlightSensor.headlightsOn})")
            last = night
            onChange(night)
        }
    }
}
