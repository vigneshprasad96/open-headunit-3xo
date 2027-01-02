package com.andrerinas.openheadunit.carplay

import android.content.Context
import android.widget.Toast
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.connection.carkey.topway.TopwayCallBridge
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
 * The wheel keys follow the connection; the car itself (its Bluetooth music, the home's
 * "Connected") joins a USB session with its connection and a wireless one when the iPhone projects.
 *
 * With the hooks set, the CarPlay stack never shows a screen of its own: Back, the car icon in
 * CarPlay and the round Home button go to this app's home, its settings requests to Head Unit
 * Settings, and its connecting screen wears the home's look.
 */
object CarPlaySession {

    private const val PREFS = "carplay_launcher"
    private const val KEY_DROP_BLUETOOTH = "drop_bluetooth_during_carplay"
    private const val KEY_MIC_BOOST = "microphone_boost_db"
    private const val KEY_FRAME_END_MARKER = "frame_end_marker"
    private const val KEY_MIC_CHANNEL = "microphone_channel"
    private const val KEY_SHOW_ALL = "show_all_carplay_settings"
    private const val KEY_WHEEL_TRACKS = "wheel_track_keys"
    const val WHEEL_TRACKS_AUTO = "auto"
    const val WHEEL_TRACKS_CARPLAY = "carplay"
    const val WHEEL_TRACKS_CAR = "car"

    /** "Steering-wheel track buttons" (2.6.1): who sends next/previous to the iPhone during CarPlay. */
    val wheelTrackModes = listOf(WHEEL_TRACKS_AUTO, WHEEL_TRACKS_CARPLAY, WHEEL_TRACKS_CAR)

    fun wheelTrackKeys(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_WHEEL_TRACKS, WHEEL_TRACKS_AUTO)!!
            .takeIf { it in wheelTrackModes } ?: WHEEL_TRACKS_AUTO

    fun setWheelTrackKeys(context: Context, value: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_WHEEL_TRACKS, value).apply()
    }

    /** "Show every CarPlay setting" (2.6.0): off shows only the everyday rows of the CarPlay tab. */
    fun showAllSettings(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_SHOW_ALL, false)

    fun setShowAllSettings(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_SHOW_ALL, value).apply()
    }
    private const val KEY_ECHO_SUPPRESSION = "echo_suppression"

    /** "Microphone channel" (2.6.0): auto / left / right / mix / mono. See OpenHeadunitFlags.microphoneChannel. */
    val micChannels = listOf("auto", "left", "right", "mix", "mono")

    fun micChannel(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_MIC_CHANNEL, "auto")!!
            .takeIf { it in micChannels } ?: "auto"

    fun setMicChannel(context: Context, value: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_MIC_CHANNEL, value).apply()
        com.shilapi.xcertplay.OpenHeadunitFlags.microphoneChannel = value
    }

    /** "Echo suppression" (2.6.0): strong (-50/-25 dB, as since 2.4.9) or normal (-40/-15 dB). */
    val echoSuppressions = listOf("strong", "normal")

    fun echoSuppression(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ECHO_SUPPRESSION, "strong")!!
            .takeIf { it in echoSuppressions } ?: "strong"

    fun setEchoSuppression(context: Context, value: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_ECHO_SUPPRESSION, value).apply()
        com.shilapi.xcertplay.OpenHeadunitFlags.echoSuppression = value
    }

    /**
     * "Faster CarPlay screen": end each video frame with a marker so the unit's decoder shows it without
     * waiting for the next one (OpenHeadunitFlags.frameEndMarker). On by default since 2.5.2.
     */
    fun frameEndMarker(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_FRAME_END_MARKER, true)

    fun setFrameEndMarker(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_FRAME_END_MARKER, value).apply()
        com.shilapi.xcertplay.OpenHeadunitFlags.frameEndMarker = value
    }

    /** "Your voice on calls": the boost on CarPlay's microphone, in dB. The far end found +10 feeble (2026-12-03). */
    val micBoosts = listOf(10, 16, 22)
    const val DEFAULT_MIC_BOOST = 16

    fun micBoost(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_MIC_BOOST, DEFAULT_MIC_BOOST)

    fun setMicBoost(context: Context, db: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_MIC_BOOST, db).apply()
        com.shilapi.xcertplay.OpenHeadunitFlags.microphoneGainDb = db.toFloat()
    }

    /**
     * Whether the car's Bluetooth module lets go of the iPhone when CarPlay asks (disableBluetooth),
     * so calls can only go over CarPlay. On by default: kept on the car's Bluetooth, the iPhone also
     * rings the module, and TopWay's service then mutes Android's music path, which carries the
     * CarPlay call, so the caller was not heard. The module reconnects the phone when CarPlay ends
     * (TopwayCallBridge). Never while wireless CarPlay's Bluetooth runs through the module itself.
     */
    fun dropBluetoothDuringCarPlay(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_DROP_BLUETOOTH, true)

    fun setDropBluetoothDuringCarPlay(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_DROP_BLUETOOTH, value).apply()
    }

    private const val KEY_MATCH_RATE = "match_unit_sample_rate"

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

    private const val KEY_CLOCK_TRIM = "music_clock_trim"

    /**
     * CarPlay music keeps the head unit's audio clock in step with the iPhone's by trimming the playback
     * rate, learning this unit's drift (a hardware constant) as it plays. That used to start from zero at
     * every app start, so on this unit wired CarPlay music sounded rough for the first minutes of each
     * drive (the owner's report) while it re-learned. Kept here between drives: saved at most every 30 s
     * while it moves, read back at start.
     */
    private fun keepClockTrim(app: Context) {
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = prefs.getFloat(KEY_CLOCK_TRIM, 0f).toDouble()
        com.shilapi.xcertplay.OpenHeadunitFlags.savedClockTrim = saved
        AppLog.i("CarPlay: music clock trim starts at ${"%.4f".format(saved * 100)} % (learned on earlier drives)")
        var lastSaved = saved
        var lastSavedAt = 0L
        com.shilapi.xcertplay.OpenHeadunitFlags.onClockTrimLearned = { trim ->
            val now = android.os.SystemClock.elapsedRealtime()
            if (kotlin.math.abs(trim - lastSaved) >= 0.0002 && now - lastSavedAt >= 30_000L) {
                lastSaved = trim
                lastSavedAt = now
                prefs.edit().putFloat(KEY_CLOCK_TRIM, trim.toFloat()).apply()
            }
        }
    }

    private val _active = MutableStateFlow(false)

    /**
     * The car is part of a CarPlay session: its Bluetooth music released, the home saying Connected.
     * USB: from the connection on, as always. Wireless: only while the iPhone projects
     * ([OpenHeadunitBridge.onProjectionChanged]), so an attempt that never gets that far changes
     * nothing in the car.
     */
    val active: StateFlow<Boolean> = _active.asStateFlow()

    private val searchHold = AndroidAutoSearchHold()

    /** The search for an Android Auto phone waits: CarPlay runs, or is connecting. Any thread. */
    fun holdsAndroidAutoSearch(): Boolean = searchHold.held(android.os.SystemClock.elapsedRealtime())

    private fun setActive(on: Boolean) {
        _active.value = on
        searchHold.projection(android.os.SystemClock.elapsedRealtime(), on)
    }

    /** A wireless attempt is under way and the iPhone has not projected in it. Main thread. */
    private var attemptWithoutPicture = false

    /** The car joined a wireless session (at its picture), so the picture's end ends it too. Main thread. */
    private var joinedWireless = false

    /**
     * The iPhone asked the car to drop Bluetooth before the car had joined the wireless session (the
     * picture's event comes on its own): done when it joins, forgotten when the session ends first.
     */
    private var handoffPending = false
    private var handoffDevice: String? = null

    fun install(context: Context) {
        val app = context.applicationContext
        CarPlayTopwayKeys.install(app)
        CarPlayUnplugWatcher.install(app)
        CarPlayWireless.install(app)
        applySampleRate(app)
        keepClockTrim(app)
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
        // Horizon and Nebula have their own connecting screen, with Home on it; the others keep DiPlay's.
        OpenHeadunitBridge.waitingScreen = { activity, actions ->
            if (ConnectingScreen.isFor(activity)) ConnectingScreen(activity, actions) else null
        }
        // CarPlay's own car icon (Mahindra, in its dock) opens the same home as the Home button.
        com.shilapi.xcertplay.OpenHeadunitFlags.carHomeIntent = { ctx -> TopwayForegroundKeeper.homeIntent(ctx) }
        com.shilapi.xcertplay.OpenHeadunitFlags.microphoneGainDb = micBoost(app).toFloat()
        com.shilapi.xcertplay.OpenHeadunitFlags.frameEndMarker = frameEndMarker(app)
        com.shilapi.xcertplay.OpenHeadunitFlags.microphoneChannel = micChannel(app)
        com.shilapi.xcertplay.OpenHeadunitFlags.echoSuppression = echoSuppression(app)
        OpenHeadunitBridge.paintWaitingScreen = { panel, icon, title, lines, buttons ->
            CarPlayScreenDecor.paintWaitingScreen(panel, icon, title, lines, buttons)
        }
        // The car's own Bluetooth module: its music released while CarPlay plays and given back after,
        // and its link with the iPhone dropped when the iPhone asks, so calls come through CarPlay.
        val bluetooth = com.andrerinas.openheadunit.App.provide(app).topwayCallBridge
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        com.shilapi.xcertplay.OpenHeadunitFlags.onBluetoothHandoff = { deviceId ->
            main.post { onBluetoothHandoff(app, bluetooth, deviceId) }
        }
        // TopWay plays the app it names as its navigation app on the front speakers only; not CarPlay.
        com.shilapi.xcertplay.OpenHeadunitFlags.onAudioTrackBuilt = { track ->
            com.andrerinas.openheadunit.connection.carkey.topway.TopwayAudioNavi.clear(track)
        }
        com.shilapi.xcertplay.OpenHeadunitFlags.onPromptTrackBuilt = { track -> FmWithCarPlay.keepPromptOverRadio(track) }
        OpenHeadunitBridge.onSessionChanged = { running ->
            if (running) releaseDummyVpn(app)
            searchHold.connection(android.os.SystemClock.elapsedRealtime(), running)
            if (running) {
                attemptWithoutPicture = OpenHeadunitBridge.sessionWireless()
            } else if (attemptWithoutPicture) {
                attemptWithoutPicture = false
                WifiJoinLog.linkQuality(app, "a CarPlay attempt ended before the picture")
            }
            FmWithCarPlay.onSessionChanged(app, running)
            when {
                !running -> {
                    if (_active.value) {
                        AppLog.i("CarPlay: session ended")
                        CarPlayWireless.onSessionEnded()
                    }
                    setActive(false)
                    CarPlayTopwayKeys.onSessionChanged(false)
                    carLeaves(bluetooth)
                }
                OpenHeadunitBridge.sessionWireless() -> {
                    // Wireless: the wheel keys listen from now on; the car joins in once the iPhone projects.
                    if (!_active.value) AppLog.i("CarPlay: wireless connection; the car joins in when the iPhone projects")
                    CarPlayTopwayKeys.onSessionChanged(true)
                }
                else -> {
                    // USB, as before: the car joins in with the connection.
                    if (!_active.value) AppLog.i("CarPlay: session started")
                    setActive(true)
                    CarPlayTopwayKeys.onSessionChanged(true)
                    carJoins(app, bluetooth, wireless = false)
                }
            }
        }
        OpenHeadunitBridge.onProjectionChanged = { projecting ->
            CarPlayScreenDecor.onProjectionChanged(projecting)
            if (projecting) {
                wirelessProjects(app, bluetooth)
            } else {
                handoffPending = false
                if (joinedWireless) {
                    AppLog.i("CarPlay: session ended (wireless: the iPhone stopped projecting)")
                    CarPlayWireless.onSessionEnded()
                    setActive(false)
                    carLeaves(bluetooth)
                }
            }
        }
    }

    /**
     * Self Mode's dummy VPN routes all of this app's IPv4 nowhere. TCP connections the iPhone opens survive
     * it, but not the clock's UDP packets: the iPhone was then told to play music at a time that never came,
     * and it stalled until the VPN's two-minute limit (logs of 2026-12-27 to 31).
     */
    private fun releaseDummyVpn(app: Context) {
        val vpn = com.andrerinas.openheadunit.utils.VpnControl
        if (!vpn.isSelfModeRunning()) return
        AppLog.w("CarPlay: Self Mode's dummy VPN is up; closing it, it blocks CarPlay's clock")
        vpn.stopVpn(app)
    }

    /** A wireless session's picture is up: the car joins in. Nothing for USB, which joined at its connection. */
    private fun wirelessProjects(app: Context, bluetooth: TopwayCallBridge) {
        if (_active.value || !OpenHeadunitBridge.sessionWireless()) return
        AppLog.i("CarPlay: session started (wireless: the iPhone projects)")
        setActive(true)
        attemptWithoutPicture = false
        carJoins(app, bluetooth, wireless = true)
    }

    /**
     * The car joins the session: Bluetooth music released (the module's link kept when it carries this
     * session's Bluetooth), automatic starts trusted again, and a handoff that came first carried out.
     */
    private fun carJoins(app: Context, bluetooth: TopwayCallBridge, wireless: Boolean) {
        joinedWireless = wireless
        bluetooth.onCarPlayChanged(true, keepModuleLink = wireless && moduleCarriesSession())
        CarPlayWireless.onSessionStarted(app)
        MusicOnConnect.onJoined(app)
        if (handoffPending) {
            handoffPending = false
            onBluetoothHandoff(app, bluetooth, handoffDevice)
        }
    }

    /** The car leaves the session (idempotent): music given back, or the dropped phone asked back. */
    private fun carLeaves(bluetooth: TopwayCallBridge) {
        MusicOnConnect.onLeft()
        joinedWireless = false
        handoffPending = false
        handoffDevice = null
        bluetooth.onCarPlayChanged(false)
    }

    /**
     * The iPhone sent disableBluetooth during its AirPlay session: the car's module lets go of it, so
     * calls come through CarPlay. Not when the session's Bluetooth runs through the module (that link
     * carries it), nor when the driver turned it off; for a wireless session only once the car has
     * joined in, since the handoff can come before the picture's event. Main thread.
     */
    /**
     * The car's module still carries this session's Bluetooth. Not over gocsdk's Zlink socket
     * ([ZjSocketRoute]): there the iPhone closes that channel itself a second after CarPlay moves to
     * Wi-Fi (seen 2026-12-02), and the module's phone link kept after it took the iPhone's calls: TopWay's
     * call screen switched the car's sound to its silent Bluetooth phone path while CarPlay's call
     * audio played unheard.
     */
    private fun moduleCarriesSession(): Boolean =
        OpenHeadunitBridge.sessionOverCarModule() && !ZjSocketRoute.available()

    /** Over the Zlink socket, how long after the iPhone's request the module's phone link is dropped. */
    private const val ZLINK_DROP_DELAY_MS = 3_000L

    private fun onBluetoothHandoff(app: Context, bluetooth: TopwayCallBridge, deviceId: String?) {
        when {
            moduleCarriesSession() ->
                AppLog.i("CarPlay: the iPhone asked the car to drop Bluetooth (device=$deviceId); kept: " +
                    "the car's module carries this session's Bluetooth")
            !dropBluetoothDuringCarPlay(app) ->
                AppLog.i("CarPlay: the iPhone asked the car to drop Bluetooth (device=$deviceId); " +
                    "kept, as set in Settings")
            !_active.value && !OpenHeadunitBridge.sessionActive() -> {
                handoffPending = true
                handoffDevice = deviceId
                AppLog.i("CarPlay: the iPhone asked the car to drop Bluetooth (device=$deviceId); " +
                    "dropping once its picture session is up")
            }
            OpenHeadunitBridge.sessionOverCarModule() -> {
                // Zlink socket: let CarPlay finish moving onto Wi-Fi before the module lets the iPhone go.
                wirelessProjects(app, bluetooth)
                AppLog.i("CarPlay: the iPhone asked the car to drop Bluetooth (device=$deviceId); dropping the " +
                    "module's phone link in ${ZLINK_DROP_DELAY_MS / 1000} s, so calls come through CarPlay")
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    if (_active.value) bluetooth.dropLinkForCarPlay(deviceId)
                }, ZLINK_DROP_DELAY_MS)
            }
            else -> {
                // The picture may be up before its event arrives: the car joins in first.
                wirelessProjects(app, bluetooth)
                bluetooth.dropLinkForCarPlay(deviceId)
            }
        }
    }
}
