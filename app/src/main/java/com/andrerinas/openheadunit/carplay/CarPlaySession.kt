package com.andrerinas.openheadunit.carplay

import android.content.Context
import android.widget.Toast
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.main.bento.TopwayForegroundKeeper
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.ToastUtils
import com.shilapi.xcertplay.OpenHeadunitBridge
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Hooks Open Headunit into the CarPlay stack once, at app start, and says whether a CarPlay session
 * runs (for the home's CarPlay card and the wheel keys). Updated on the main thread.
 *
 * With the hooks set, the CarPlay stack never shows a screen of its own: Back, the car icon in
 * CarPlay and the round Home button go to this app's home, its settings requests to Head Unit
 * Settings, and its connecting screen wears the home's look.
 */
object CarPlaySession {

    private const val PREFS = "carplay_launcher"
    private const val KEY_DROP_BLUETOOTH = "drop_bluetooth_during_carplay"

    /**
     * Whether the car's Bluetooth module lets go of the iPhone when CarPlay asks (disableBluetooth),
     * so calls can only go over CarPlay. On by default: kept on the car's Bluetooth, the iPhone also
     * rings the module, and TopWay's service then mutes Android's music path, which carries the
     * CarPlay call, so the caller was not heard. The module reconnects the phone when CarPlay ends
     * (TopwayCallBridge).
     */
    fun dropBluetoothDuringCarPlay(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_DROP_BLUETOOTH, true)

    fun setDropBluetoothDuringCarPlay(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_DROP_BLUETOOTH, value).apply()
    }

    private const val KEY_MATCH_RATE = "match_unit_sample_rate"

    /** Module route: how long after disableBluetooth the module lets go of the iPhone (see install). */
    private const val MODULE_DROP_DELAY_MS = 6_000L

    /**
     * CarPlay at the unit's own sample rate. Only offered when the unit's output runs at 44.1 kHz:
     * CarPlay then sends 44.1 kHz instead of 48, so Android does not resample music before the DAC
     * (most music is 44.1 kHz to begin with). Off until the driver tries it: DiPlay normally runs at 48.
     */
    fun matchUnitSampleRate(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_MATCH_RATE, false)

    fun setMatchUnitSampleRate(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_MATCH_RATE, value).apply()
        applySampleRate(context)
    }

    /** Hands the rate to the CarPlay stack, which reads it when the next session starts. */
    fun applySampleRate(context: Context) {
        val native = com.andrerinas.openheadunit.utils.AudioOutputInfo.nativeSampleRate(context)
        val rate = if (matchUnitSampleRate(context) && native == 44_100) 44_100 else 48_000
        com.shilapi.xcertplay.OpenHeadunitFlags.entertainmentSampleRate = rate
        AppLog.i("CarPlay: music offered at $rate Hz (unit output ${native ?: "?"} Hz, match=${matchUnitSampleRate(context)})")
    }

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    fun install(context: Context) {
        val app = context.applicationContext
        CarPlayTopwayKeys.install(app)
        CarPlayUnplugWatcher.install(app)
        CarPlayWireless.install(app)
        applySampleRate(app)
        OpenHeadunitBridge.extraReport = { ctx ->
            listOf(
                runCatching { com.andrerinas.openheadunit.utils.AudioOutputInfo.summary(ctx) }.getOrElse { "Audio output: ${it.javaClass.simpleName}" },
                runCatching { com.andrerinas.openheadunit.connection.carkey.topway.TopwayNavigationMix.report(ctx) }.getOrElse { "Navigation mix: ${it.javaClass.simpleName}" },
                runCatching { WirelessCheck.reportLines(ctx) }.getOrElse { "Wireless check: ${it.javaClass.simpleName}" },
            ).joinToString("\n")
        }
        AppLog.i(com.andrerinas.openheadunit.utils.AudioOutputInfo.summary(app))
        com.andrerinas.openheadunit.connection.carkey.topway.TopwayNavigationMix.logOnce(app)
        OpenHeadunitBridge.cancelDiPlayUpdateChecks(app)
        OpenHeadunitBridge.carName = app.getString(R.string.carplay_car_name)
        OpenHeadunitBridge.quickMenuEnabled = false
        OpenHeadunitBridge.hostScreenIntent = { ctx, page ->
            when (page) {
                "settings" -> CarPlayLauncher.settingsIntent(ctx)
                "setup-error" -> {
                    AppLog.w("CarPlay: the CarPlay screen could not start (no accessory identity in this build?)")
                    ToastUtils.showToast(ctx, ctx.getString(R.string.carplay_unavailable), Toast.LENGTH_LONG, force = true)
                    TopwayForegroundKeeper.homeIntent(ctx)
                }
                else -> TopwayForegroundKeeper.homeIntent(ctx)
            }
        }
        OpenHeadunitBridge.decorateScreen = { activity, root -> CarPlayScreenDecor.addHomeButton(activity, root) }
        OpenHeadunitBridge.paintWaitingScreen = { panel, icon, title, lines, buttons ->
            CarPlayScreenDecor.paintWaitingScreen(panel, icon, title, lines, buttons)
        }
        // The car's own Bluetooth module: its music released while CarPlay plays and given back after,
        // and its link with the iPhone dropped when the iPhone asks, so calls come through CarPlay.
        val bluetooth = com.andrerinas.openheadunit.App.provide(app).topwayCallBridge
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        com.shilapi.xcertplay.OpenHeadunitFlags.onBluetoothHandoff = { deviceId ->
            // Over the car's module, the module also carries CarPlay's Bluetooth start until the
            // iPhone has moved it to Wi-Fi: let go of the phone a little later, not under that link.
            val overModule = OpenHeadunitBridge.sessionWireless() &&
                CarPlayWireless.route(app) == CarPlayWireless.Route.CAR_MODULE
            main.postDelayed({
                if (dropBluetoothDuringCarPlay(app)) {
                    bluetooth.dropLinkForCarPlay(deviceId)
                } else {
                    AppLog.i("CarPlay: the iPhone asked the car to drop Bluetooth (device=$deviceId); " +
                        "kept, as set in Settings")
                }
            }, if (overModule) MODULE_DROP_DELAY_MS else 0L)
        }
        OpenHeadunitBridge.onSessionChanged = { running ->
            if (_active.value != running) AppLog.i("CarPlay: session ${if (running) "started" else "ended"}")
            _active.value = running
            CarPlayTopwayKeys.onSessionChanged(running)
            bluetooth.onCarPlayChanged(running)
            if (running) CarPlayWireless.onSessionStarted(app)
        }
    }
}
