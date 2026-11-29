package com.andrerinas.openheadunit.carplay

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.AppLog
import com.shilapi.xcertplay.CarPlaySettings
import com.shilapi.xcertplay.OpenHeadunitBridge
import com.shilapi.xcertplay.transport.BluetoothLinkCheck
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * "Check this head unit" in the CarPlay settings: whether wireless CarPlay can work on this unit,
 * and what is still missing. It answers in the car what cannot be known from the outside:
 *
 *  - whether Android itself has Bluetooth here, or only the TopWay module (which apps cannot use);
 *  - whether that Bluetooth lets apps open connections at all (some Allwinner units hand apps no
 *    socket manager, DiPlay #709) and whether its links are real (some "connect" in a few ms and
 *    never carry a byte): a connect to a service no iPhone offers must fail, and take time doing it;
 *  - whether the chosen iPhone answers on its CarPlay (iAP2) Bluetooth channel, which is what DiPlay
 *    opens first. The link is closed again at once; nothing is sent over it;
 *  - Wi-Fi: on, 5 GHz or only 2.4, Wi-Fi Direct, and what the car hotspot mode still needs.
 *
 * Blocking, up to about half a minute when it talks to the iPhone: call it off the main thread.
 */
object WirelessCheck {

    enum class Level { OK, WARN, FAIL, INFO }

    /**
     * What a row is about. Essential rows (identity, Wi-Fi) must pass for either Bluetooth route;
     * Android Bluetooth and the car's module are two routes, and one of them working is enough.
     */
    enum class Group { ESSENTIAL, ANDROID_BT, MODULE, OTHER }

    data class Row(val level: Level, val title: String, val detail: String, val group: Group = Group.OTHER)

    class Result(val rows: List<Row>, val verdict: Level, val summary: String, val at: Long) {
        fun asText(): String = buildString {
            appendLine("Wireless check ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(at))}: $verdict, $summary")
            rows.forEach { appendLine("  [${it.level}] ${it.title}: ${it.detail}") }
        }.trimEnd()
    }

    /** The iPhone's iAP2 service over Bluetooth, the one DiPlay connects to first. */
    private const val IAP2_IPHONE_UUID = "00000000-deca-fade-deca-deafdecacafe"
    private const val CONNECT_TIMEOUT_MS = 12_000L
    /** How long each module enable_type is watched for the iPhone. */
    private const val MODULE_PROBE_MS = 12_000L
    private const val PREFS = "carplay_wireless_check"
    private const val KEY_LAST = "last_result"

    fun run(context: Context, talkToIphone: Boolean = true): Result {
        val c = context.applicationContext
        val rows = mutableListOf<Row>()
        var group = Group.ESSENTIAL
        fun add(level: Level, title: Int, detail: String) {
            rows += Row(level, c.getString(title), detail, group)
        }

        // --- The CarPlay identity ---------------------------------------------------------------
        if (CarPlayLauncher.hasIdentity(c)) add(Level.OK, R.string.cpw_check_identity, c.getString(R.string.cpw_check_identity_ok))
        else add(Level.FAIL, R.string.cpw_check_identity, c.getString(R.string.cpw_check_identity_missing))
        group = Group.ANDROID_BT

        // --- Android's own Bluetooth ------------------------------------------------------------
        val adapter = CarPlayWireless.adapter(c)
        val bluetoothOn = adapter != null && runCatching { adapter.state == BluetoothAdapter.STATE_ON }.getOrDefault(false)
        when {
            adapter == null -> add(Level.FAIL, R.string.cpw_check_bluetooth, c.getString(R.string.cpw_check_bluetooth_none))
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
                    add(Level.FAIL, R.string.cpw_check_sockets, c.getString(R.string.cpw_check_sockets_missing))
                } else {
                    add(Level.WARN, R.string.cpw_check_sockets, c.getString(R.string.cpw_check_sockets_error, describe(e)))
                }
            }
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
        var iphoneAnswered = false
        if (talkToIphone && adapter != null && bluetoothOn && socketsWork && chosen != null) {
            if (OpenHeadunitBridge.screenOpen() || OpenHeadunitBridge.sessionActive()) {
                add(Level.INFO, R.string.cpw_check_link, c.getString(R.string.cpw_check_link_skipped_session))
            } else {
                runCatching { adapter.cancelDiscovery() }
                val control = timedConnect(chosen, UUID.randomUUID())
                AppLog.i("CarPlay wireless check: control connect ${control.connected} in ${control.millis} ms ${control.error?.let(::describe) ?: ""}")
                when {
                    control.error != null && BluetoothLinkCheck.socketServiceMissing(control.error) ->
                        add(Level.FAIL, R.string.cpw_check_link, c.getString(R.string.cpw_check_sockets_missing))
                    control.connected && control.millis < BluetoothLinkCheck.INSTANT_CONNECT_MILLIS ->
                        add(Level.FAIL, R.string.cpw_check_link, c.getString(R.string.cpw_check_link_unreal, control.millis))
                    else -> {
                        val iap2 = timedConnect(chosen, UUID.fromString(IAP2_IPHONE_UUID))
                        AppLog.i("CarPlay wireless check: iAP2 connect ${iap2.connected} in ${iap2.millis} ms ${iap2.error?.let(::describe) ?: ""}")
                        when {
                            iap2.connected && iap2.millis >= BluetoothLinkCheck.INSTANT_CONNECT_MILLIS -> {
                                iphoneAnswered = true
                                add(Level.OK, R.string.cpw_check_link, c.getString(R.string.cpw_check_link_ok, iap2.millis))
                            }
                            iap2.connected -> add(Level.FAIL, R.string.cpw_check_link, c.getString(R.string.cpw_check_link_unreal, iap2.millis))
                            iap2.timedOut -> add(Level.WARN, R.string.cpw_check_link, c.getString(R.string.cpw_check_link_timeout))
                            else -> add(Level.WARN, R.string.cpw_check_link,
                                c.getString(R.string.cpw_check_link_refused, iap2.error?.let(::describe) ?: "?"))
                        }
                    }
                }
            }
        }

        // --- The car's own Bluetooth module (the other route) ---------------------------------------
        group = Group.MODULE
        var moduleAnswered = false
        val moduleReachable = ModuleCarPlayRoute.daemonReachable()
        val moduleEvidence = runCatching { com.andrerinas.openheadunit.utils.BluetoothHelper.externalBtEvidence }.getOrNull()
        when {
            !moduleReachable -> add(Level.INFO, R.string.cpw_check_module_route,
                c.getString(R.string.cpw_check_module_unreachable, moduleEvidence ?: c.getString(R.string.cpw_check_module_no_markers)))
            !talkToIphone -> add(Level.INFO, R.string.cpw_check_module_route, c.getString(R.string.cpw_check_module_reachable))
            OpenHeadunitBridge.screenOpen() || OpenHeadunitBridge.sessionActive() ->
                add(Level.INFO, R.string.cpw_check_module_route, c.getString(R.string.cpw_check_link_skipped_session))
            else -> for (type in ModuleCarPlayRoute.ENABLE_TYPES) {
                val probe = ModuleCarPlayRoute.probe(type, MODULE_PROBE_MS)
                AppLog.i("CarPlay wireless check: module enable_type=$type linked=${probe.linked} iap2=${probe.iap2} " +
                    "bytes=${probe.firstBytes} frames=${probe.frames}")
                val frames = probe.frames.take(3).joinToString("; ").ifEmpty { "-" }
                when {
                    probe.iap2 -> {
                        moduleAnswered = true
                        add(Level.OK, R.string.cpw_check_module_route, c.getString(R.string.cpw_check_module_iap2, type, probe.firstBytes))
                    }
                    probe.linked -> add(Level.WARN, R.string.cpw_check_module_route,
                        c.getString(R.string.cpw_check_module_linked, type, probe.firstBytes ?: "-", frames))
                    else -> add(Level.WARN, R.string.cpw_check_module_route, c.getString(R.string.cpw_check_module_no_link, type, frames))
                }
                if (moduleAnswered) break
            }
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

        // --- Verdict --------------------------------------------------------------------------------
        // Essential rows decide alone; of the two Bluetooth routes, one answering is enough.
        val now = System.currentTimeMillis()
        val essentialFail = rows.firstOrNull { it.level == Level.FAIL && it.group == Group.ESSENTIAL }
        val androidFail = rows.firstOrNull { it.level == Level.FAIL && it.group == Group.ANDROID_BT }
        val essentialWarn = rows.any { it.level == Level.WARN && it.group == Group.ESSENTIAL }
        val route = when {
            iphoneAnswered -> c.getString(R.string.cpw_check_route_android)
            moduleAnswered -> c.getString(R.string.cpw_check_route_module)
            else -> null
        }
        val result = when {
            essentialFail != null -> Result(rows, Level.FAIL, c.getString(R.string.cpw_check_verdict_fail, essentialFail.title), now)
            route != null && !essentialWarn -> Result(rows, Level.OK, c.getString(R.string.cpw_check_verdict_ok_route, route), now)
            route != null -> Result(rows, Level.WARN, c.getString(R.string.cpw_check_verdict_ok_route_but, route), now)
            androidFail != null && !moduleReachable ->
                Result(rows, Level.FAIL, c.getString(R.string.cpw_check_verdict_no_route, androidFail.title), now)
            else -> Result(rows, Level.WARN, c.getString(R.string.cpw_check_verdict_unproven), now)
        }
        AppLog.i(result.asText())
        if (talkToIphone) {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LAST, result.asText()).apply()
        }
        return result
    }

    /** For the CarPlay report: a quick check (without the iPhone) and the last full one. */
    fun reportLines(context: Context): String = buildString {
        appendLine(run(context, talkToIphone = false).asText().replaceFirst("Wireless check", "Wireless check (quick)"))
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST, null)?.let {
            appendLine("Last full $it".replaceFirst("Last full Wireless check", "Last full wireless check"))
        }
    }.trimEnd()

    private class Attempt(val connected: Boolean, val millis: Long, val error: Throwable?, val timedOut: Boolean)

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
