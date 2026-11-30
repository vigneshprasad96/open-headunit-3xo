package com.andrerinas.openheadunit.carplay

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.AppLog
import com.shilapi.xcertplay.CarPlaySettings
import com.shilapi.xcertplay.OpenHeadunitBridge
import com.shilapi.xcertplay.transport.BluetoothLinkCheck
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * "Check this head unit" in the CarPlay settings: whether wireless CarPlay can work on this unit,
 * over which Bluetooth, and what is still missing. It answers in the car what cannot be known from
 * the outside:
 *
 *  - whether Android itself has Bluetooth here, or only the TopWay module (which apps cannot use);
 *  - whether that Bluetooth lets apps open connections at all (some Allwinner units hand apps no
 *    socket manager, DiPlay #709) and whether its links are real (some "connect" in a few ms and
 *    never carry a byte): a connect to a service no iPhone offers must fail, and take time doing it;
 *  - whether the chosen iPhone answers over Android's Bluetooth the way DiPlay starts: it connects
 *    to the iPhone's CarPlay (iAP2) channel, sends the iAP2 marker, and only the iPhone's marker
 *    answer counts. A link that connects and carries nothing (measured on units with an external
 *    module, `ExternalBtPolicy`) fails here, as it would fail CarPlay;
 *  - whether the car's own Bluetooth module can carry CarPlay instead ([ModuleCarPlayRoute.probe]):
 *    no such service, busy, no phone, no CarPlay answer, or the iPhone answering;
 *  - Wi-Fi: on, 5 GHz or only 2.4, Wi-Fi Direct, and what the car hotspot mode still needs.
 *
 * Blocking, up to about a minute when it talks to the iPhone: call it off the main thread.
 */
object WirelessCheck {

    enum class Level { OK, WARN, FAIL, INFO }

    /**
     * What a row is about. Essential rows (identity, Wi-Fi) must pass for either Bluetooth route;
     * Android Bluetooth and the car's module are two routes, and one of them working is enough.
     */
    enum class Group { ESSENTIAL, ANDROID_BT, MODULE, OTHER }

    /** What the check proved about one Bluetooth route to the iPhone. */
    enum class Answer {
        /** The iPhone answered with CarPlay data over it. */
        WORKS,

        /** It cannot reach the iPhone on this unit. */
        NO,

        /** Not proven either way (not tested, or something to do first). */
        UNKNOWN,
    }

    data class Row(val level: Level, val title: String, val detail: String, val group: Group = Group.OTHER)

    class Result(
        val rows: List<Row>,
        val verdict: Level,
        val summary: String,
        val at: Long,
        /** Over Android's Bluetooth. */
        val android: Answer = Answer.UNKNOWN,
        /** Over the car's Bluetooth module. */
        val module: Answer = Answer.UNKNOWN,
    ) {
        fun asText(): String = buildString {
            appendLine("Wireless check ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(at))}: $verdict, $summary " +
                "[Android Bluetooth $android, car's Bluetooth $module]")
            rows.forEach { appendLine("  [${it.level}] ${it.title}: ${it.detail}") }
        }.trimEnd()
    }

    /**
     * True while a full check talks to the iPhone and the car's module. Its connections make the
     * iPhone's Bluetooth connect, which would otherwise look like a reason to start CarPlay by itself.
     */
    @Volatile var running: Boolean = false
        private set

    /** The iPhone's iAP2 service over Bluetooth, the one DiPlay connects to first. */
    private const val IAP2_IPHONE_UUID = "00000000-deca-fade-deca-deafdecacafe"
    /** One Bluetooth connect gives up after this long. */
    private const val CONNECT_TIMEOUT_MS = 10_000L
    /** How long the iPhone has to answer the iAP2 marker over Android's Bluetooth. */
    private const val ECHO_WAIT_MS = 6_000L

    /** How long CarPlay's start is tried through an adapter whose links "connect" at once. */
    private const val FACADE_WAIT_MS = 12_000L

    /** As DiPlay: the iAP2 marker again every second until the iPhone answers. */
    private const val MARKER_RESEND_MS = 1_000L
    /** The whole check stays within three minutes, the driver's 45 s tap on the iPhone included. */
    private const val TOTAL_BUDGET_MS = 180_000L

    /** How long the check waits for the driver to tap the car in the iPhone's CarPlay settings. */
    private const val CALL_IN_WAIT_MS = 45_000L
    private const val PREFS = "carplay_wireless_check"
    private const val KEY_LAST = "last_result"
    private const val KEY_LAST_JOURNAL = "last_module_journal"

    /**
     * Runs the check. With [talkToIphone] false (the CarPlay report's quick check) nothing is sent to
     * the iPhone or the car's module. [onProgress] gets a short line for each slow step.
     */
    fun run(
        context: Context,
        talkToIphone: Boolean = true,
        onProgress: (String) -> Unit = {},
        facts: ModuleFacts.Facts? = null,
    ): Result {
        if (!talkToIphone) return runChecks(context, false, onProgress, facts)
        running = true
        try {
            return runChecks(context, true, onProgress, facts)
        } finally {
            running = false
        }
    }

    private fun runChecks(
        context: Context,
        talkToIphone: Boolean,
        onProgress: (String) -> Unit,
        knownFacts: ModuleFacts.Facts?,
    ): Result {
        val c = context.applicationContext
        val deadline = SystemClock.elapsedRealtime() + TOTAL_BUDGET_MS
        val rows = mutableListOf<Row>()
        var group = Group.ESSENTIAL
        fun add(level: Level, title: Int, detail: String) {
            rows += Row(level, c.getString(title), detail, group)
        }
        fun progress(text: Int, vararg args: Any) {
            runCatching { onProgress(c.getString(text, *args)) }
        }
        // Asked again before each test: a CarPlay start can begin while the check runs.
        fun sessionOpen() = OpenHeadunitBridge.screenOpen() || OpenHeadunitBridge.sessionActive()
        var android = Answer.UNKNOWN
        var module = Answer.UNKNOWN

        // --- A CarPlay connection already there -------------------------------------------------
        // Connected wirelessly: that is the answer. A start that has not connected (a CarPlay screen
        // still trying, e.g. the automatic start retrying) is stopped first, so the tests below run
        // instead of being skipped; never a USB session. Found in the car: the check skipped every
        // iPhone test because an automatic start was retrying in the background.
        if (talkToIphone && sessionOpen()) {
            if (OpenHeadunitBridge.sessionActive() && OpenHeadunitBridge.sessionWireless()) {
                if (CarPlayWireless.route(c) == CarPlayWireless.Route.CAR_MODULE) module = Answer.WORKS else android = Answer.WORKS
                add(Level.OK, R.string.cpw_check_running_now_title, c.getString(R.string.cpw_check_running_now))
            } else if (!OpenHeadunitBridge.sessionActive() && CarPlayLauncher.attachedIphone(c) == null) {
                AppLog.i("CarPlay wireless check: stopping a CarPlay start that has not connected, to test")
                val done = CountDownLatch(1)
                Handler(Looper.getMainLooper()).post {
                    runCatching { OpenHeadunitBridge.endSession("head unit check") }
                    done.countDown()
                }
                done.await(3, TimeUnit.SECONDS)
                SystemClock.sleep(2_000) // let Android's Bluetooth let go of that attempt's link
                add(Level.INFO, R.string.cpw_check_stopped_attempt_title, c.getString(R.string.cpw_check_stopped_attempt))
            }
        }

        // --- The CarPlay identity ---------------------------------------------------------------
        if (CarPlayLauncher.hasIdentity(c)) add(Level.OK, R.string.cpw_check_identity, c.getString(R.string.cpw_check_identity_ok))
        else add(Level.FAIL, R.string.cpw_check_identity, c.getString(R.string.cpw_check_identity_missing))
        group = Group.ANDROID_BT

        // --- Android's own Bluetooth ------------------------------------------------------------
        val adapter = CarPlayWireless.adapter(c)
        val bluetoothOn = adapter != null && runCatching { adapter.state == BluetoothAdapter.STATE_ON }.getOrDefault(false)
        when {
            adapter == null -> {
                android = Answer.NO
                add(Level.FAIL, R.string.cpw_check_bluetooth, c.getString(R.string.cpw_check_bluetooth_none))
            }
            bluetoothOn -> add(Level.OK, R.string.cpw_check_bluetooth,
                c.getString(R.string.cpw_check_bluetooth_on, runCatching { adapter.name }.getOrNull() ?: "?"))
            else -> add(Level.WARN, R.string.cpw_check_bluetooth, c.getString(R.string.cpw_check_bluetooth_off))
        }

        // --- Can apps open Bluetooth connections? ------------------------------------------------
        var socketsWork = false
        if (adapter != null && bluetoothOn) {
            try {
                adapter.listenUsingInsecureRfcommWithServiceRecord("Open Headunit check", UUID.randomUUID()).close()
                socketsWork = true
                add(Level.OK, R.string.cpw_check_sockets, c.getString(R.string.cpw_check_sockets_ok))
            } catch (e: Throwable) {
                if (BluetoothLinkCheck.socketServiceMissing(e)) {
                    android = Answer.NO
                    add(Level.FAIL, R.string.cpw_check_sockets, c.getString(R.string.cpw_check_sockets_missing))
                } else {
                    // Only the listening kind failed; CarPlay dials the iPhone, which is tested below.
                    add(Level.INFO, R.string.cpw_check_sockets, c.getString(R.string.cpw_check_sockets_listen_failed, describe(e)))
                }
            }
        }
        // The channel the iPhone calls when the driver taps the car in its CarPlay settings.
        val listenable = if (adapter != null && bluetoothOn) CarBluetoothProbe.listenOptions(adapter) else emptyList()
        if (listenable.isNotEmpty()) {
            val text = listenable.joinToString("; ") { (what, error) -> "$what: ${error ?: "yes"}" }
            AppLog.i("CarPlay wireless check: listening for the iPhone: $text")
            add(if (listenable.any { it.first.startsWith("CarPlay") && it.second == null }) Level.OK else Level.INFO,
                R.string.cpw_check_call_in_listen, text)
        }

        // --- The iPhone ---------------------------------------------------------------------------
        val chosen = CarPlayWireless.chosenIphone(c)
        if (adapter != null) {
            val bonded = CarPlayWireless.bonded(c)
            when {
                chosen != null -> add(Level.OK, R.string.cpw_check_iphone, c.getString(
                    if (CarPlayWireless.isConnected(chosen)) R.string.cpw_check_iphone_chosen_connected else R.string.cpw_check_iphone_chosen,
                    CarPlayWireless.name(chosen)))
                CarPlaySettings.iphoneAddress(c) != null ->
                    add(Level.WARN, R.string.cpw_check_iphone, c.getString(R.string.cpw_check_iphone_unpaired))
                bonded.any(CarPlayWireless::looksLikeIphone) ->
                    add(Level.WARN, R.string.cpw_check_iphone, c.getString(R.string.cpw_check_iphone_not_chosen))
                else -> add(Level.WARN, R.string.cpw_check_iphone, c.getString(R.string.cpw_check_iphone_none))
            }
        }

        // --- Does the iPhone answer over this Bluetooth? ------------------------------------------
        if (talkToIphone && adapter != null && bluetoothOn && android != Answer.NO && chosen != null) {
            AppLog.i("CarPlay wireless check: listening sockets ${if (socketsWork) "work" else "failed"}; testing the iPhone link")
            if (sessionOpen()) {
                add(Level.INFO, R.string.cpw_check_link, c.getString(R.string.cpw_check_link_skipped_session))
            } else {
                progress(R.string.cpw_check_step_android, CarPlayWireless.name(chosen))
                runCatching { adapter.cancelDiscovery() }
                val control = timedConnect(chosen, UUID.randomUUID())
                AppLog.i("CarPlay wireless check: control connect ${control.connected} in ${control.millis} ms ${control.error?.let(::describe) ?: ""}")
                when {
                    control.error != null && BluetoothLinkCheck.socketServiceMissing(control.error) -> {
                        android = Answer.NO
                        add(Level.FAIL, R.string.cpw_check_link, c.getString(R.string.cpw_check_sockets_missing))
                    }
                    control.connected && control.millis < BluetoothLinkCheck.INSTANT_CONNECT_MILLIS -> {
                        // An instant "connect" to a service no phone has: no radio reached the iPhone
                        // yet. On some units that adapter is a front for the maker's module, which may
                        // still pass bytes on, so CarPlay's start is tried anyway (as DiPlay's engine
                        // does: an instant link that delivers bytes counts as real). Found in the car:
                        // "connects in 27 ms", with the iPhone listed as paired on the Android side.
                        // Hang-proof (2.1.3's blocking read here never returned on this unit).
                        val facade = CarBluetoothProbe.dial(chosen, FACADE_WAIT_MS)
                        AppLog.i("CarPlay wireless check: instant link; CarPlay's start through it: ${facade.summary()}")
                        if (facade.connected && facade.echoMillis != null) {
                            android = Answer.WORKS
                            add(Level.OK, R.string.cpw_check_link, c.getString(R.string.cpw_check_link_facade_ok, facade.echoMillis))
                        } else {
                            android = Answer.NO
                            add(Level.FAIL, R.string.cpw_check_link, c.getString(R.string.cpw_check_link_unreal, control.millis) + " " +
                                c.getString(R.string.cpw_check_link_facade_none, FACADE_WAIT_MS / 1000,
                                    facade.bytes, facade.firstHex ?: "-") + " (${facade.summary()})")
                        }
                    }
                    else -> {
                        val iap2 = iap2Exchange(chosen)
                        AppLog.i("CarPlay wireless check: iAP2 connect ${iap2.connected} in ${iap2.connectMillis} ms, " +
                            "marker answer ${iap2.echoMillis?.let { "in $it ms" } ?: "none"}, " +
                            "received ${iap2.replyBytes} bytes [${iap2.reply ?: "-"}] ${iap2.error?.let(::describe) ?: ""}")
                        when {
                            iap2.error != null && BluetoothLinkCheck.socketServiceMissing(iap2.error) -> {
                                android = Answer.NO
                                add(Level.FAIL, R.string.cpw_check_link, c.getString(R.string.cpw_check_sockets_missing))
                            }
                            iap2.connected && iap2.echoMillis != null -> {
                                android = Answer.WORKS
                                add(Level.OK, R.string.cpw_check_link, c.getString(R.string.cpw_check_link_ok, iap2.echoMillis))
                            }
                            iap2.connected && iap2.connectMillis < BluetoothLinkCheck.INSTANT_CONNECT_MILLIS -> {
                                android = Answer.NO
                                add(Level.FAIL, R.string.cpw_check_link, c.getString(R.string.cpw_check_link_unreal, iap2.connectMillis))
                            }
                            iap2.connected && iap2.reply != null -> {
                                android = Answer.NO
                                add(Level.FAIL, R.string.cpw_check_link, c.getString(R.string.cpw_check_link_wrong_reply, iap2.reply))
                            }
                            iap2.connected -> {
                                android = Answer.NO
                                add(Level.FAIL, R.string.cpw_check_link, c.getString(R.string.cpw_check_link_silent,
                                    iap2.connectMillis, ECHO_WAIT_MS / 1000,
                                    iap2.writeError?.let { "not sent, ${describe(it)}" } ?: "sent"))
                            }
                            iap2.timedOut -> add(Level.WARN, R.string.cpw_check_link, c.getString(R.string.cpw_check_link_timeout))
                            else -> add(Level.WARN, R.string.cpw_check_link,
                                c.getString(R.string.cpw_check_link_refused, iap2.error?.let(::describe) ?: "?"))
                        }
                    }
                }
            }
        }

        // --- The iPhone calling the car (Settings > General > CarPlay > the car) -----------------------
        // Found in the car: the iPhone lists the car's Bluetooth under Other Cars, so the module
        // announces CarPlay. If an app can listen on CarPlay's channel, the driver taps the car on the
        // iPhone now and the check sees whether that call reaches this app and answers iAP2.
        group = Group.MODULE
        val canListen = listenable.any { it.first.startsWith("CarPlay") && it.second == null }
        if (talkToIphone && adapter != null && canListen && !sessionOpen()) {
            IphoneCallIn.disarm() // the check listens itself meanwhile
            val car = CarPlayWireless.carBluetoothName ?: c.getString(R.string.cpw_check_call_in_your_car)
            progress(R.string.cpw_check_step_call_in, car, CALL_IN_WAIT_MS / 1000)
            val call = CarBluetoothProbe.await(adapter, CALL_IN_WAIT_MS)
            AppLog.i("CarPlay wireless check: the iPhone calling in: ${call?.summary() ?: "cannot listen"}")
            when {
                call == null -> Unit
                call.connected && call.echoMillis != null -> {
                    module = Answer.WORKS
                    add(Level.OK, R.string.cpw_check_call_in, c.getString(R.string.cpw_check_call_in_ok, call.echoMillis))
                }
                call.connected -> add(Level.FAIL, R.string.cpw_check_call_in, c.getString(R.string.cpw_check_call_in_silent, call.summary()))
                else -> add(Level.WARN, R.string.cpw_check_call_in, c.getString(R.string.cpw_check_call_in_none, car, call.summary()))
            }
            CarPlayWireless.applyRoute(c) // listen again if that route is chosen
        }

        // --- The car's own Bluetooth module (the other route) ---------------------------------------
        group = Group.MODULE
        val facts = knownFacts ?: ModuleFacts.collect(c)
        when {
            // The report's quick check: nothing is dialled, only what the system shows.
            !talkToIphone -> when (facts.daemonListening) {
                true -> add(Level.INFO, R.string.cpw_check_module_route, c.getString(R.string.cpw_check_module_reachable))
                false -> {
                    if (module != Answer.WORKS) module = Answer.NO
                    add(Level.FAIL, R.string.cpw_check_module_route, c.getString(R.string.cpw_check_module_unreachable, facts.summary()))
                }
                null -> add(Level.INFO, R.string.cpw_check_module_route, c.getString(R.string.cpw_check_module_not_tested, facts.summary()))
            }
            sessionOpen() -> add(Level.INFO, R.string.cpw_check_module_route, c.getString(R.string.cpw_check_link_skipped_session))
            else -> {
                progress(R.string.cpw_check_step_module)
                // Leave a little of the minute for the rows after this one.
                val outcome = ModuleCarPlayRoute.probe(ModuleCarPlayRoute.PROBE_MS_PER_TYPE, deadline = deadline - 2_000L)
                AppLog.i("CarPlay wireless check: module ${outcome.technical()}")
                val phone = outcome.phone?.label() ?: c.getString(R.string.cpw_check_module_the_phone)
                val details = outcome.tried.joinToString("; ") { it.summary() }
                when (outcome.kind) {
                    ModuleProbeOutcome.Kind.NOT_LISTENING -> {
                        if (module != Answer.WORKS) module = Answer.NO
                        add(Level.FAIL, R.string.cpw_check_module_route,
                            c.getString(R.string.cpw_check_module_unreachable, facts.summary(listening = false)))
                    }
                    ModuleProbeOutcome.Kind.BUSY -> when {
                        outcome.ownAndroidAuto ->
                            add(Level.WARN, R.string.cpw_check_module_route, c.getString(R.string.cpw_check_module_busy_aa))
                        outcome.ownCarPlay ->
                            add(Level.INFO, R.string.cpw_check_module_route, c.getString(R.string.cpw_check_link_skipped_session))
                        else -> add(Level.WARN, R.string.cpw_check_module_route, c.getString(R.string.cpw_check_module_busy,
                            listOf(details, facts.summary()).filter { it.isNotBlank() }.joinToString("; ")))
                    }
                    ModuleProbeOutcome.Kind.NO_PHONE ->
                        add(Level.WARN, R.string.cpw_check_module_route, c.getString(R.string.cpw_check_module_no_phone, details))
                    ModuleProbeOutcome.Kind.NO_CARPLAY -> {
                        if (module != Answer.WORKS) module = Answer.NO
                        add(Level.FAIL, R.string.cpw_check_module_route, c.getString(R.string.cpw_check_module_no_carplay, phone, details))
                    }
                    ModuleProbeOutcome.Kind.CARPLAY_OK -> {
                        module = Answer.WORKS
                        add(Level.OK, R.string.cpw_check_module_route, c.getString(R.string.cpw_check_module_iap2,
                            phone, outcome.enableType ?: 0, outcome.firstBytes ?: "-"))
                    }
                }
            }
        }

        // --- The car module's data line (2.3.1) ------------------------------------------------------
        // 2.3.0's check on the 3XO: Android's Bluetooth is a front (links "connect" in 3 ms, nothing
        // listens) and no bridge serves the module on 127.0.0.1:3152, but /dev/zj_bt_serial sits next to
        // the module's UART. If this app can open it, the driver taps the car on the iPhone and the check
        // reads what arrives (read only), then lists what else on the unit names the module.
        if (talkToIphone) {
            val nodes = CarModuleLine.probe()
            try {
                AppLog.i("CarPlay wireless check: module line: ${nodes.joinToString("; ") { it.summary() }}")
                val line = nodes.firstOrNull { it.fd != null && it.path.endsWith("zj_bt_serial") }
                add(if (line != null) Level.INFO else Level.WARN, R.string.cpw_check_module_line,
                    nodes.joinToString("\n") { it.summary() })
                val left = deadline - SystemClock.elapsedRealtime()
                val fd = line?.fd
                if (fd != null && !sessionOpen() && left > 15_000L) {
                    val car = CarPlayWireless.carBluetoothName ?: c.getString(R.string.cpw_check_call_in_your_car)
                    val wait = minOf(CALL_IN_WAIT_MS, left - 5_000L)
                    progress(R.string.cpw_check_step_call_in, car, wait / 1000)
                    val heard = CarModuleLine.listen(fd, wait)
                    AppLog.i("CarPlay wireless check: module line heard: ${heard.summary()}")
                    add(when {
                        heard.iap2 -> Level.OK
                        heard.bytes > 0 -> Level.INFO
                        else -> Level.WARN
                    }, R.string.cpw_check_module_line_heard, heard.summary())
                }
            } finally {
                nodes.forEach { it.close() }
            }
            val software = runCatching { CarModuleLine.software(c) }.getOrElse { "unreadable (${it.javaClass.simpleName})" }
            AppLog.i("CarPlay wireless check: module software: ${software.replace('\n', ' ')}")
            add(Level.INFO, R.string.cpw_check_module_software, software)
        }

        // --- Wi-Fi --------------------------------------------------------------------------------
        group = Group.ESSENTIAL
        val pm = c.packageManager
        val wifi = runCatching { c.getSystemService(WifiManager::class.java) }.getOrNull()
        val wifiOn = runCatching { wifi?.isWifiEnabled }.getOrNull() == true
        if (wifi == null) {
            add(Level.FAIL, R.string.cpw_check_wifi, c.getString(R.string.cpw_check_wifi_none))
        } else if (!wifiOn) {
            add(Level.WARN, R.string.cpw_check_wifi, c.getString(R.string.cpw_check_wifi_off))
        } else {
            val fiveGhz = runCatching { wifi.is5GHzBandSupported }.getOrNull()
            if (fiveGhz == true) add(Level.OK, R.string.cpw_check_wifi, c.getString(R.string.cpw_check_wifi_5ghz))
            else add(Level.WARN, R.string.cpw_check_wifi, c.getString(R.string.cpw_check_wifi_24ghz))
        }
        when (CarPlaySettings.wifiMode(c)) {
            CarPlaySettings.WifiMode.WIFI_DIRECT ->
                if (pm.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)) {
                    add(Level.OK, R.string.cpw_check_wifi_direct, c.getString(R.string.cpw_check_wifi_direct_ok))
                } else {
                    add(Level.FAIL, R.string.cpw_check_wifi_direct, c.getString(R.string.cpw_check_wifi_direct_none))
                }
            CarPlaySettings.WifiMode.CAR_HOTSPOT -> {
                if (CarPlaySettings.hotspotName(c).isBlank()) {
                    add(Level.WARN, R.string.cpw_check_hotspot, c.getString(R.string.cpw_check_hotspot_no_name))
                } else if (CarPlaySettings.startHotspot(c) && !CarPlaySettings.canStartHotspot(c)) {
                    add(Level.WARN, R.string.cpw_check_hotspot, c.getString(R.string.cpw_check_hotspot_no_permission))
                } else {
                    add(Level.OK, R.string.cpw_check_hotspot, c.getString(
                        if (CarPlaySettings.startHotspot(c)) R.string.cpw_check_hotspot_auto else R.string.cpw_check_hotspot_manual,
                        CarPlaySettings.hotspotName(c)))
                }
            }
        }

        // --- Location (Android 6 to 12 tie Wi-Fi Direct and Bluetooth search to it) ---------------
        group = Group.OTHER
        if (Build.VERSION.SDK_INT in 23..32) {
            val granted = ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            val serviceOn = runCatching {
                val lm = c.getSystemService(LocationManager::class.java)
                if (Build.VERSION.SDK_INT >= 28) lm?.isLocationEnabled == true
                else lm?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true || lm?.isProviderEnabled(LocationManager.NETWORK_PROVIDER) == true
            }.getOrDefault(true)
            when {
                !granted -> add(Level.WARN, R.string.cpw_check_location, c.getString(R.string.cpw_check_location_permission))
                !serviceOn -> add(Level.WARN, R.string.cpw_check_location, c.getString(R.string.cpw_check_location_off))
                else -> add(Level.OK, R.string.cpw_check_location, c.getString(R.string.cpw_check_location_ok))
            }
        }

        // --- The car's own Bluetooth module ---------------------------------------------------------
        val topway = runCatching { pm.getPackageInfo("com.tw.bt", 0); true }.getOrDefault(false)
        if (topway) add(Level.INFO, R.string.cpw_check_module, c.getString(R.string.cpw_check_module_info))

        // --- Facts for the next software ways (root, a radio Android does not use, the Wi-Fi chip) ---
        val unit = runCatching { UnitFacts.collect() }.getOrNull()
        if (unit != null) {
            AppLog.i("CarPlay wireless check: unit facts: ${unit.summary()}")
            add(Level.INFO, R.string.cpw_check_unit, unit.summary() + "; car address: " + UnitFacts.addressSummary(c))
        }

        // --- Verdict --------------------------------------------------------------------------------
        // Essential rows decide alone; of the two Bluetooth routes, one answering is enough, and only
        // an iPhone's CarPlay answer counts as working. Neither working means USB only.
        val now = System.currentTimeMillis()
        val essentialFail = rows.firstOrNull { it.level == Level.FAIL && it.group == Group.ESSENTIAL }
        val essentialWarn = rows.any { it.level == Level.WARN && it.group == Group.ESSENTIAL }
        val chosenRoute = CarPlayWireless.route(c)
        val androidRoute = c.getString(
            if (chosenRoute == CarPlayWireless.Route.ANDROID_BLUETOOTH) R.string.cpw_check_route_android_chosen
            else R.string.cpw_check_route_android)
        val moduleRoute = c.getString(
            if (chosenRoute == CarPlayWireless.Route.CAR_MODULE) R.string.cpw_check_route_module_chosen
            else R.string.cpw_check_route_module)
        val route = if (android == Answer.WORKS) androidRoute else moduleRoute
        val kind = verdictOf(essentialFail != null, essentialWarn, android, module)
        val summary = when (kind) {
            Verdict.ESSENTIAL_MISSING -> c.getString(R.string.cpw_check_verdict_fail, essentialFail?.title ?: "?")
            Verdict.BOTH_ROUTES -> c.getString(R.string.cpw_check_verdict_both)
            Verdict.ROUTE -> c.getString(R.string.cpw_check_verdict_ok_route, route)
            Verdict.ROUTE_WITH_TODO -> c.getString(R.string.cpw_check_verdict_ok_route_but, route)
            Verdict.USB_ONLY -> c.getString(R.string.cpw_check_verdict_no_route)
            Verdict.ONLY_ANDROID_LEFT -> c.getString(R.string.cpw_check_verdict_android_left)
            Verdict.ONLY_MODULE_LEFT -> c.getString(R.string.cpw_check_verdict_module_left)
            Verdict.UNPROVEN -> c.getString(R.string.cpw_check_verdict_unproven)
        }
        val result = Result(rows, kind.level, summary, now, android, module)
        AppLog.i(result.asText())
        if (talkToIphone) {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_LAST, result.asText())
                .putString(KEY_LAST_JOURNAL, ModuleCarPlayRoute.journalLines().joinToString("\n") { "  $it" })
                .apply()
        }
        return result
    }

    /** The check's final answer, before it is put in words. */
    internal enum class Verdict(val level: Level) {
        /** Something both routes need is missing (identity, Wi-Fi). */
        ESSENTIAL_MISSING(Level.FAIL),

        /** The iPhone answered over both Bluetooth routes. */
        BOTH_ROUTES(Level.OK),

        /** The iPhone answered over one route. */
        ROUTE(Level.OK),

        /** One route works, and a Wi-Fi row still has something to improve. */
        ROUTE_WITH_TODO(Level.WARN),

        /** Neither Bluetooth reaches the iPhone: CarPlay only works with the cable. */
        USB_ONLY(Level.FAIL),

        /** The car's Bluetooth is ruled out; Android Bluetooth is not proven yet. */
        ONLY_ANDROID_LEFT(Level.WARN),

        /** Android Bluetooth is ruled out; the car's Bluetooth is not proven yet. */
        ONLY_MODULE_LEFT(Level.WARN),

        /** Nothing proven either way yet. */
        UNPROVEN(Level.WARN),
    }

    /**
     * Essential rows decide alone; of the two Bluetooth routes one answering is enough, and only the
     * iPhone's CarPlay answer counts as working. Both ruled out means USB only.
     */
    internal fun verdictOf(essentialFail: Boolean, essentialWarn: Boolean, android: Answer, module: Answer): Verdict = when {
        essentialFail -> Verdict.ESSENTIAL_MISSING
        android == Answer.WORKS && module == Answer.WORKS ->
            if (essentialWarn) Verdict.ROUTE_WITH_TODO else Verdict.BOTH_ROUTES
        android == Answer.WORKS || module == Answer.WORKS ->
            if (essentialWarn) Verdict.ROUTE_WITH_TODO else Verdict.ROUTE
        android == Answer.NO && module == Answer.NO -> Verdict.USB_ONLY
        module == Answer.NO -> Verdict.ONLY_ANDROID_LEFT
        android == Answer.NO -> Verdict.ONLY_MODULE_LEFT
        else -> Verdict.UNPROVEN
    }

    /**
     * For the CarPlay report: a quick check (nothing sent to the iPhone or the car's module), the
     * facts about the car's Bluetooth, the module route's journal, and the last full check.
     */
    fun reportLines(context: Context): String = buildString {
        val facts = ModuleFacts.collect(context)
        appendLine(run(context, talkToIphone = false, facts = facts).asText().replaceFirst("Wireless check", "Wireless check (quick)"))
        appendLine("Car's Bluetooth facts:")
        facts.lines().forEach { appendLine("  $it") }
        appendLine("  unit: ${runCatching { UnitFacts.collect().summary() }.getOrElse { "unreadable (${it.javaClass.simpleName})" }}")
        appendLine("  module address from the daemon: ${ModuleCarPlayRoute.knownAddress() ?: "not read yet"}; " +
            "last CarPlay start through it: ${ModuleCarPlayRoute.lastFailure?.let { "failed ($it)" } ?: "no failure recorded"}; " +
            "last module check: ${ModuleCarPlayRoute.lastProbe?.kind ?: "none in this run of the app"}")
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val journal = ModuleCarPlayRoute.journalLines()
        if (journal.isNotEmpty()) {
            appendLine("Car's Bluetooth journal (last ${journal.size} lines):")
            journal.forEach { appendLine("  $it") }
        } else {
            prefs.getString(KEY_LAST_JOURNAL, null)?.takeIf { it.isNotBlank() }?.let {
                appendLine("Car's Bluetooth journal of the last full check:")
                appendLine(it)
            }
        }
        prefs.getString(KEY_LAST, null)?.let {
            appendLine("Last full $it".replaceFirst("Last full Wireless check", "Last full wireless check"))
        }
    }.trimEnd()

    private class Attempt(val connected: Boolean, val millis: Long, val error: Throwable?, val timedOut: Boolean)

    /** What the iPhone's CarPlay channel did with the iAP2 marker. */
    private class Exchange(
        val connected: Boolean,
        val connectMillis: Long,
        /** Why the connect failed. */
        val error: Throwable?,
        val timedOut: Boolean,
        /** Milliseconds from sending the marker to the iPhone's marker answer; null when none came. */
        val echoMillis: Long? = null,
        /** The first bytes received, as hex; null when nothing came. */
        val reply: String? = null,
        val replyBytes: Long = 0,
        /** Why sending the marker failed, if it did. */
        val writeError: Throwable? = null,
    )

    /**
     * Connects to the iPhone's iAP2 channel the way DiPlay does (a secure link), sends the iAP2 marker
     * and waits up to [ECHO_WAIT_MS] for the iPhone's marker answer, then closes the link. A link that
     * only "connects" gets no answer, and that is what this tells apart.
     */
    @SuppressLint("MissingPermission")
    /**
     * Opens the iPhone's iAP2 channel and sends the iAP2 marker once a second, as DiPlay does, until
     * the iPhone echoes it or [waitMillis] runs out. Resending matters on units whose Android Bluetooth
     * is a front for the maker's module: their "connect" returns at once, and a single marker sent
     * before the module has reached the iPhone would be lost.
     */
    private fun iap2Exchange(device: BluetoothDevice, waitMillis: Long = ECHO_WAIT_MS): Exchange {
        val socket: BluetoothSocket = try {
            device.createRfcommSocketToServiceRecord(UUID.fromString(IAP2_IPHONE_UUID))
        } catch (e: Throwable) {
            return Exchange(false, 0, e, false)
        }
        val guard = SocketGuard(socket, CONNECT_TIMEOUT_MS)
        val start = SystemClock.elapsedRealtime()
        try {
            try {
                socket.connect()
            } catch (e: Throwable) {
                return Exchange(false, SystemClock.elapsedRealtime() - start, e, guard.fired)
            }
            val connectMillis = SystemClock.elapsedRealtime() - start
            guard.extend(waitMillis)
            if (guard.fired) return Exchange(false, connectMillis, null, true)
            val scanner = Iap2Detect.Scanner()
            var echoMillis: Long? = null
            var writeError: Throwable? = null
            val sentAt = SystemClock.elapsedRealtime()
            val answered = AtomicBoolean(false)
            var resender: Thread? = null
            try {
                val output = socket.outputStream
                output.write(Iap2Detect.MARKER)
                // Some units refuse the flush ioctl although the bytes are queued (DiPlay #582).
                try { output.flush() } catch (_: IOException) { }
                resender = Thread({
                    while (!answered.get() && !guard.fired) {
                        try { Thread.sleep(MARKER_RESEND_MS) } catch (_: InterruptedException) { return@Thread }
                        if (answered.get() || guard.fired) return@Thread
                        try {
                            output.write(Iap2Detect.MARKER)
                            try { output.flush() } catch (_: IOException) { }
                        } catch (_: Throwable) {
                            return@Thread
                        }
                    }
                }, "carplay-check-marker").apply { isDaemon = true; start() }
            } catch (e: Throwable) {
                writeError = e
            }
            if (writeError == null) {
                try {
                    val input = socket.inputStream
                    val buffer = ByteArray(64)
                    while (echoMillis == null) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        scanner.feed(buffer, 0, read)
                        when (scanner.start()) {
                            Iap2Detect.Start.MARKER -> echoMillis = SystemClock.elapsedRealtime() - sentAt
                            Iap2Detect.Start.OTHER -> break
                            else -> Unit
                        }
                    }
                } catch (_: Throwable) {
                    // The guard closed the link when the time was up, or the link dropped.
                }
            }
            answered.set(true)
            resender?.interrupt()
            return Exchange(true, connectMillis, null, false, echoMillis, scanner.firstHex(16), scanner.total, writeError)
        } finally {
            guard.stop()
            runCatching { socket.close() }
        }
    }

    /** Closes [socket] once its time is up, which is the only way to end a blocking Bluetooth connect or read. */
    private class SocketGuard(private val socket: BluetoothSocket, firstMillis: Long) {
        @Volatile private var deadline = SystemClock.elapsedRealtime() + firstMillis
        @Volatile private var stopped = false
        @Volatile var fired = false
            private set
        private val thread = Thread({
            while (!stopped) {
                if (SystemClock.elapsedRealtime() >= deadline) {
                    fired = true
                    runCatching { socket.close() }
                    return@Thread
                }
                try {
                    Thread.sleep(50)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
        }, "carplay-check-guard").apply {
            isDaemon = true
            start()
        }

        /** From now, [millis] more before the socket is closed. */
        fun extend(millis: Long) {
            deadline = SystemClock.elapsedRealtime() + millis
        }

        fun stop() {
            stopped = true
            thread.interrupt()
        }
    }

    /** One RFCOMM connect to [uuid] on [device], closed again at once. Gives up after [CONNECT_TIMEOUT_MS]. */
    private fun timedConnect(device: BluetoothDevice, uuid: UUID): Attempt {
        val socket: BluetoothSocket = try {
            device.createInsecureRfcommSocketToServiceRecord(uuid)
        } catch (e: Throwable) {
            return Attempt(false, 0, e, false)
        }
        val timedOut = AtomicBoolean(false)
        val watchdog = Thread({
            try {
                Thread.sleep(CONNECT_TIMEOUT_MS)
                timedOut.set(true)
                runCatching { socket.close() }
            } catch (_: InterruptedException) {
            }
        }, "carplay-check-timeout").apply { isDaemon = true; start() }
        val start = SystemClock.elapsedRealtime()
        return try {
            socket.connect()
            val millis = SystemClock.elapsedRealtime() - start
            Attempt(true, millis, null, false)
        } catch (e: Throwable) {
            Attempt(false, SystemClock.elapsedRealtime() - start, e, timedOut.get())
        } finally {
            watchdog.interrupt()
            runCatching { socket.close() }
        }
    }

    private fun describe(e: Throwable): String = e.javaClass.simpleName + (e.message?.let { ": ${it.take(120)}" } ?: "")
}
