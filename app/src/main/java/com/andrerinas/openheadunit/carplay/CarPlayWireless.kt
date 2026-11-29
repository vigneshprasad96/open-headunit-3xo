package com.andrerinas.openheadunit.carplay

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.connection.CommManager
import com.andrerinas.openheadunit.utils.AppLog
import com.shilapi.xcertplay.CarPlaySettings
import com.shilapi.xcertplay.OpenHeadunitBridge

/**
 * Wireless Apple CarPlay on this unit: the part Open Headunit adds around DiPlay's wireless engine.
 *
 * Wireless CarPlay starts over Bluetooth. DiPlay opens an iAP2 link to the iPhone through Android's
 * Bluetooth (not the TopWay module, which only carries the car's calls and music), sends it the
 * Wi-Fi details, and the rest runs over Wi-Fi. So the iPhone must be paired with the unit's
 * *Android* Bluetooth and chosen here ([CarPlaySettings.iphoneAddress]).
 *
 * This object starts CarPlay by itself when that iPhone's Bluetooth connects (the car starting, the
 * driver getting in) and when the app starts with it already connected, unless the driver turned
 * that off, a CarPlay or Android Auto session already runs, or an iPhone is plugged in (USB wins).
 */
object CarPlayWireless {

    /**
     * Which Bluetooth starts wireless CarPlay: Android's own (the iPhone paired with the unit's
     * Android Bluetooth), or the car's module (the phone paired as for calls, reached through the
     * vendor daemon by [ModuleCarPlayRoute]; experimental).
     */
    enum class Route { ANDROID_BLUETOOTH, CAR_MODULE }

    private const val PREFS = "carplay_launcher"
    private const val KEY_AUTO_START = "wireless_auto_start"
    private const val KEY_ROUTE = "wireless_bt_route"
    private const val KEY_MODULE_PHONE = "wireless_module_phone"

    fun route(context: Context): Route =
        if (context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ROUTE, null) == Route.CAR_MODULE.name)
            Route.CAR_MODULE else Route.ANDROID_BLUETOOTH

    fun setRoute(context: Context, route: Route) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_ROUTE, route.name).apply()
        applyRoute(context)
    }

    /** Tells the CarPlay stack which Bluetooth to start over; read when a wireless session starts. */
    fun applyRoute(context: Context) {
        val module = CarPlaySettings.wireless(context) && route(context) == Route.CAR_MODULE
        com.shilapi.xcertplay.OpenHeadunitFlags.moduleRoute = if (module) ModuleCarPlayRoute else null
        AppLog.i("CarPlay wireless: Bluetooth route ${if (module) "car's module (experimental)" else "Android Bluetooth"}")
    }

    /** The phone the car's module had when a module CarPlay session last started: that phone starts CarPlay. */
    private fun modulePhone(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_MODULE_PHONE, null)

    @Volatile private var moduleLinkAddress: String? = null

    /**
     * A CarPlay session started: automatic starts are trusted again, and over the module its phone is
     * the one to start CarPlay for from now on.
     */
    fun onSessionStarted(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (OpenHeadunitBridge.sessionWireless()) prefs.edit().putInt(KEY_AUTO_MISSES, 0).apply()
        val address = moduleLinkAddress ?: return
        if (OpenHeadunitBridge.sessionWireless() && route(context) == Route.CAR_MODULE) {
            prefs.edit().putString(KEY_MODULE_PHONE, address).apply()
        }
    }

    /** Automatic starts in a row that never reached a session; at [MAX_AUTO_MISSES] they stop. */
    private const val KEY_AUTO_MISSES = "wireless_auto_misses"
    private const val MAX_AUTO_MISSES = 3

    /** The driver changed the wireless setup: give automatic starts a fresh chance. */
    fun resetAutoMisses(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_AUTO_MISSES, 0).apply()
    }

    /** Several ACL events arrive while one phone connects; one start per burst. */
    private const val DEBOUNCE_MS = 15_000L

    /** After app start, how long to wait before looking for an iPhone already on Bluetooth. */
    private const val LAUNCH_CHECK_DELAY_MS = 6_000L

    /** After a wired session ends by unplugging, how long before wireless takes over. */
    private const val AFTER_UNPLUG_DELAY_MS = 4_000L

    private val main = Handler(Looper.getMainLooper())
    private var installed = false
    private var lastStartAt = 0L

    fun adapter(context: Context): BluetoothAdapter? = runCatching {
        context.getSystemService(BluetoothManager::class.java)?.adapter ?: BluetoothAdapter.getDefaultAdapter()
    }.getOrNull()

    /** Start CarPlay when the chosen iPhone's Bluetooth connects. On unless the driver turned it off. */
    fun autoStart(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO_START, true)

    fun setAutoStart(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_AUTO_START, value).apply()
    }

    /** Wireless is on, and an iPhone is chosen (Android Bluetooth) or the module carries it: a start can be tried. */
    fun configured(context: Context): Boolean =
        CarPlaySettings.wireless(context) &&
            (route(context) == Route.CAR_MODULE || CarPlaySettings.iphoneAddress(context) != null)

    /** The chosen iPhone, if it is still paired with the unit's Android Bluetooth. */
    fun chosenIphone(context: Context): BluetoothDevice? {
        val address = CarPlaySettings.iphoneAddress(context) ?: return null
        return bonded(context).firstOrNull { it.address.equals(address, ignoreCase = true) }
    }

    /** Devices paired with Android's Bluetooth, iPhones first. Empty when Android has no Bluetooth. */
    fun bonded(context: Context): List<BluetoothDevice> = runCatching {
        adapter(context)?.bondedDevices.orEmpty().sortedWith(compareBy({ !looksLikeIphone(it) }, { name(it) }))
    }.getOrDefault(emptyList())

    fun looksLikeIphone(device: BluetoothDevice): Boolean = name(device).contains("iPhone", ignoreCase = true)

    fun name(device: BluetoothDevice): String =
        runCatching { device.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: device.address

    /** Whether [device] has a Bluetooth link with the unit now (hidden API; false when unknown). */
    fun isConnected(device: BluetoothDevice): Boolean = runCatching {
        BluetoothDevice::class.java.getMethod("isConnected").invoke(device) as? Boolean == true
    }.getOrDefault(false)

    fun install(context: Context) {
        if (installed) return
        installed = true
        val app = context.applicationContext
        val filter = IntentFilter(BluetoothDevice.ACTION_ACL_CONNECTED)
        // Sent by the Bluetooth process, not this app: it must be able to reach the receiver.
        ContextCompat.registerReceiver(app, aclReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        // The car's module reports its phone through TopWay's Bluetooth app (another package).
        ContextCompat.registerReceiver(app, moduleLinkReceiver,
            IntentFilter(com.andrerinas.openheadunit.connection.carkey.topway.TopwayBluetooth.ACTION_LINK_STATE),
            ContextCompat.RECEIVER_EXPORTED)
        applyRoute(app)
        main.postDelayed({ startIfIphoneAlreadyConnected(app) }, LAUNCH_CHECK_DELAY_MS)
    }

    /**
     * Module route: TopWay's Bluetooth app says a phone connected to the car's module (its broadcast
     * names the module, not the phone, so the phone is known by address only). Until a CarPlay
     * session has run over the module, any phone starts an attempt; from then on only that iPhone
     * does, so an Android phone on the car's Bluetooth is left alone.
     */
    private val moduleLinkReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val bt = com.andrerinas.openheadunit.connection.carkey.topway.TopwayBluetooth
            if (intent.getIntExtra(bt.EXTRA_ACTION, 0) != bt.LINK_CONNECTED) return
            val address = intent.getStringExtra(bt.EXTRA_BT_ADDRESS)
            moduleLinkAddress = address
            val app = context.applicationContext
            if (route(app) != Route.CAR_MODULE) return
            val remembered = modulePhone(app)
            if (remembered != null && (address == null || !address.equals(remembered, ignoreCase = true))) {
                AppLog.i("CarPlay wireless: a phone other than the CarPlay iPhone connected to the car's Bluetooth; not starting")
                return
            }
            maybeStart(app, "a phone connected to the car's Bluetooth")
        }
    }

    private val aclReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
            val device = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
            } ?: return
            val chosen = CarPlaySettings.iphoneAddress(context) ?: return
            if (!device.address.equals(chosen, ignoreCase = true)) return
            maybeStart(context.applicationContext, "the iPhone's Bluetooth connected")
        }
    }

    private fun startIfIphoneAlreadyConnected(context: Context) {
        if (route(context) == Route.CAR_MODULE) return // the module's link broadcast starts it
        val iphone = chosenIphone(context) ?: return
        if (isConnected(iphone)) maybeStart(context, "the iPhone was already on Bluetooth at start")
    }

    /**
     * After a USB session ended because the iPhone was unplugged: wireless takes over again, if it is
     * the driver's choice and the iPhone is still on the unit's Bluetooth (still in the car).
     */
    fun resumeAfterUnplug(context: Context) {
        if (!CarPlaySettings.wireless(context)) return
        CarPlaySettings.setNextStartWireless(context, true)
        main.postDelayed({
            val iphone = chosenIphone(context)
            if (route(context) == Route.CAR_MODULE) {
                // The module gives the iPhone back after a USB session (TopwayCallBridge); its link
                // broadcast then starts wireless CarPlay, and only while the iPhone is still in the car.
                lastStartAt = 0L
                AppLog.i("CarPlay wireless: iPhone unplugged; waiting for the car's module to link it again")
            } else if (iphone != null && isConnected(iphone)) {
                lastStartAt = 0L
                maybeStart(context, "the iPhone was unplugged and is still on Bluetooth")
            } else {
                AppLog.i("CarPlay wireless: iPhone unplugged and not on Bluetooth; waiting for it to connect")
            }
        }, AFTER_UNPLUG_DELAY_MS)
    }

    private fun maybeStart(context: Context, reason: String) {
        val why = blocker(context)
        if (why != null) {
            AppLog.i("CarPlay wireless: not starting ($reason): $why")
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (lastStartAt != 0L && now - lastStartAt < DEBOUNCE_MS) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val misses = prefs.getInt(KEY_AUTO_MISSES, 0)
        if (misses >= MAX_AUTO_MISSES) {
            // A setup that never connects would otherwise cover the home with a failing CarPlay
            // screen at every start. A tap on the CarPlay tile still tries, and a success resets this.
            AppLog.i("CarPlay wireless: not starting ($reason): the last $misses automatic starts never connected")
            return
        }
        lastStartAt = now
        prefs.edit().putInt(KEY_AUTO_MISSES, misses + 1).apply()
        AppLog.i("CarPlay wireless: starting, $reason (automatic start ${misses + 1} since the last session)")
        CarPlayLauncher.openWireless(context, reason)
    }

    /** Why an automatic wireless start should not happen now, or null when it can. */
    private fun blocker(context: Context): String? = when {
        !configured(context) -> "wireless is off or no iPhone is chosen"
        !autoStart(context) -> "automatic start is off"
        OpenHeadunitBridge.screenOpen() || OpenHeadunitBridge.sessionActive() -> "CarPlay is already open"
        CarPlayLauncher.attachedIphone(context) != null -> "an iPhone is plugged in (USB)"
        androidAutoRunning(context) -> "Android Auto is running"
        !CarPlayLauncher.hasIdentity(context) -> "this build has no CarPlay identity"
        else -> null
    }

    private fun androidAutoRunning(context: Context): Boolean = runCatching {
        App.provide(context).commManager.connectionState.value is CommManager.ConnectionState.TransportStarted
    }.getOrDefault(false)
}
