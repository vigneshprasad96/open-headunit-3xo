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
 * *Android* Bluetooth and chosen here ([CarPlaySettings.iphoneAddress]). That pairing is for
 * CarPlay's start only: the iPhone's calls and music stay on the car's module ([AndroidSideProfiles]).
 *
 * This object starts CarPlay by itself when that iPhone connects to the unit: to the car's module
 * (TopWay's link broadcast, by address: the same iPhone has the same address on both radios, and
 * the module links it whenever the driver gets in) or to Android's Bluetooth, and when the app
 * starts with it already connected. Not when the driver turned that off, a CarPlay or Android Auto
 * session already runs, an iPhone is plugged in (USB wins), or a session ended moments ago (the
 * module links the iPhone again right after CarPlay lets it go).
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
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val edit = prefs.edit().putString(KEY_ROUTE, route.name)
        // A new route starts fresh: the module's remembered phone belongs to the old setup.
        if (route != route(context)) edit.remove(KEY_MODULE_PHONE)
        edit.apply()
        applyRoute(context)
        if (route == Route.ANDROID_BLUETOOTH) AndroidSideProfiles.keepOnCar(context, CarPlaySettings.iphoneAddress(context))
    }

    /** The same Bluetooth address, whatever the separators and case (TopWay's broadcast and Android differ). */
    fun sameAddress(a: String?, b: String?): Boolean {
        val x = a?.filter { it.isLetterOrDigit() }?.uppercase().orEmpty()
        val y = b?.filter { it.isLetterOrDigit() }?.uppercase().orEmpty()
        return x.length == 12 && x == y
    }

    /** Tells the CarPlay stack which Bluetooth to start over; read when a wireless session starts. */
    fun applyRoute(context: Context) {
        val module = CarPlaySettings.wireless(context) && route(context) == Route.CAR_MODULE
        // The car's Bluetooth: through the module's daemon where the unit has one, else by the iPhone
        // calling the car's CarPlay channel (this unit: the iPhone lists the car under Other Cars).
        CarBluetoothRoute.context = context.applicationContext
        ZjSocketRoute.context = context.applicationContext
        com.shilapi.xcertplay.OpenHeadunitFlags.moduleRoute = if (module) CarBluetoothRoute else null
        if (module) IphoneCallIn.arm(context) else IphoneCallIn.disarm()
        AppLog.i("CarPlay wireless: Bluetooth route ${if (module) "car's module (experimental)" else "Android Bluetooth"}")
    }

    /** The phone the car's module had when a module CarPlay session last started: that phone starts CarPlay. */
    private fun modulePhone(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_MODULE_PHONE, null)?.takeIf(::isAddress)

    /** A Bluetooth address with all twelve digits. TopWay's link broadcast often names none (""). */
    fun isAddress(value: String?): Boolean = sameAddress(value, value)

    @Volatile private var moduleLinkAddress: String? = null

    /**
     * A CarPlay session started: automatic starts are trusted again, and over the module its phone is
     * the one to start CarPlay for from now on.
     */
    fun onSessionStarted(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (OpenHeadunitBridge.sessionWireless()) WifiJoinLog.sessionStarted(context)
        if (!firstSessionLogged && appStartedAt > 0L) {
            // 2.6.4: one line per car start, so a drive log shows where the seconds went.
            firstSessionLogged = true
            val now = SystemClock.elapsedRealtime()
            AppLog.i("CarPlay timing: session running %.1f s after the unit started, %.1f s after this app started (%s)"
                .format(now / 1000.0, (now - appStartedAt) / 1000.0,
                    if (OpenHeadunitBridge.sessionWireless()) "wireless" else "USB"))
        }
        if (OpenHeadunitBridge.sessionWireless()) prefs.edit().putInt(KEY_AUTO_MISSES, 0).apply()
        val address = moduleLinkAddress?.takeIf(::isAddress) ?: return
        if (OpenHeadunitBridge.sessionWireless() && route(context) == Route.CAR_MODULE) {
            prefs.edit().putString(KEY_MODULE_PHONE, address).apply()
        }
    }

    /**
     * A CarPlay session ended. The module links the iPhone again right after CarPlay lets it go, and
     * that must not reopen CarPlay over the home the driver just went back to: automatic starts
     * wait [QUIET_AFTER_SESSION_MS] (a tap on the CarPlay tile still works at once).
     */
    fun onSessionEnded() {
        sessionEndedAt = SystemClock.elapsedRealtime()
    }

    @Volatile private var sessionEndedAt = 0L

    /** When this app started (elapsedRealtime), and whether this car start's first session was timed. */
    @Volatile private var appStartedAt = 0L
    @Volatile private var firstSessionLogged = false

    /** Set when a wired session ended by unplugging: the next start is wanted, quiet period or not. */
    @Volatile private var resumeWanted = false

    private const val QUIET_AFTER_SESSION_MS = 120_000L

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
        appStartedAt = SystemClock.elapsedRealtime()
        // A long time since the unit started means it woke from sleep rather than booting.
        AppLog.i("CarPlay timing: app started %.1f s after the unit started".format(appStartedAt / 1000.0))
        // 2.6.4: every car start gets its automatic tries; three misses on one drive no longer stop
        // automatic starts on every later drive until the card is tapped.
        resetAutoMisses(app)
        // 2.6.9: the hotspot's real channel for the iPhone's Wi-Fi details, through the unit's own ADB shell
        // (Android's Wi-Fi report; no root needed) or hostapd as root. Null without an approved local ADB.
        com.shilapi.xcertplay.OpenHeadunitFlags.hotspotChannel =
            { RootAccess.channelForIphone(app) }
        switchOnHotspotAtStart(app)
        val filter = IntentFilter(BluetoothDevice.ACTION_ACL_CONNECTED)
        // Sent by the Bluetooth process, not this app: it must be able to reach the receiver.
        ContextCompat.registerReceiver(app, aclReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        // The car's module reports its phone through TopWay's Bluetooth app (another package).
        ContextCompat.registerReceiver(app, moduleLinkReceiver,
            IntentFilter(com.andrerinas.openheadunit.connection.carkey.topway.TopwayBluetooth.ACTION_LINK_STATE),
            ContextCompat.RECEIVER_EXPORTED)
        applyRoute(app)
        if (CarPlaySettings.wireless(app) && route(app) == Route.ANDROID_BLUETOOTH) {
            AndroidSideProfiles.keepOnCar(app, CarPlaySettings.iphoneAddress(app))
        }
        main.postDelayed({ startIfIphoneAlreadyConnected(app) }, LAUNCH_CHECK_DELAY_MS)
    }

    /**
     * 2.6.4: the car hotspot goes on as the app starts, not when a CarPlay attempt begins (about
     * 5 s into it), so an iPhone that keeps the network saved with Auto-Join joins it in the
     * background meanwhile. The 3XO's 2.4 GHz hotspot is never joined from CarPlay's Wi-Fi details
     * alone; an iPhone already on it connected within 0.1-2.3 s in the drive logs.
     */
    private fun switchOnHotspotAtStart(context: Context) {
        if (!CarPlaySettings.wireless(context)) return
        Thread({
            val started = SystemClock.elapsedRealtime()
            val result = runCatching {
                OpenHeadunitBridge.switchOnCarHotspot(context, HOTSPOT_AT_START_MS) { AppLog.i("CarPlay wireless: $it") }
            }.getOrElse { "failed: ${it.javaClass.simpleName} ${it.message}" } ?: return@Thread
            val now = SystemClock.elapsedRealtime()
            AppLog.i("CarPlay timing: car hotspot at start: %s in %.1f s (%.1f s after the unit started)"
                .format(result, (now - started) / 1000.0, now / 1000.0))
            // 2.6.5 experiment: the Apple device tag, which a hotspot restart drops, again at every start.
            // 2.6.9: whether the channel can be read at all (it logs what Android's Wi-Fi report says).
            Thread.sleep(1_000)
            AppLog.i("CarPlay timing: hotspot channel %s (%.1f s after the unit started)"
                .format(runCatching { RootAccess.channelForIphone(context) }.getOrNull()?.toString() ?: "unknown",
                    SystemClock.elapsedRealtime() / 1000.0))
            if (RootAccess.rootWorked(context)) {
                // 2.6.7: adbd back to root after the restart, for the channel at CarPlay's start and the tag.
                val rooted = RootAccess.ensureAdbdRoot(context) { AppLog.i("Root: $it") }
                AppLog.i("CarPlay timing: root %s (%.1f s after the unit started)"
                    .format(if (rooted) "ready" else "not available", SystemClock.elapsedRealtime() / 1000.0))
            }
            if (RootAccess.appleTag(context) && RootAccess.rootWorked(context)) {
                Thread.sleep(1_500) // hostapd's control socket comes up just after the hotspot
                val answer = RootAccess.applyAppleTag(context)
                AppLog.i("CarPlay timing: Apple tag at start: ${answer ?: "no root"} (%.1f s after the unit started)"
                    .format(SystemClock.elapsedRealtime() / 1000.0))
            }
        }, "oh-hotspot-at-start").apply { isDaemon = true }.start()
    }

    private const val HOTSPOT_AT_START_MS = 15_000L

    /** The module's last reported link, so a routine "still connected" answer is not a new connection. */
    @Volatile private var moduleLinked = false
    @Volatile private var moduleLinkedAddress: String? = null

    /** The address of the phone on the car's Bluetooth now, as TopWay last reported it; null if none or unknown. */
    fun carBluetoothPhone(): String? = moduleLinkedAddress?.takeIf { moduleLinked }

    /** Whether [address] (on the car's Bluetooth) is the iPhone CarPlay ran with, by the module route or the chosen one. */
    fun isCarPlayPhone(context: Context, address: String?): Boolean =
        address != null && (sameAddress(address, modulePhone(context)) || sameAddress(address, CarPlaySettings.iphoneAddress(context)))

    /** The car's Bluetooth name as the iPhone sees it ("Mahindra"), from TopWay's link broadcast; null until one came. */
    @Volatile var carBluetoothName: String? = null
        private set

    /**
     * The iPhone called the car's CarPlay channel ([IphoneCallIn]): start wireless CarPlay, unless a
     * CarPlay screen is already waiting for that call, the iPhone is on USB, or Android Auto runs.
     * The driver asked for it on the iPhone, so the automatic-start limits do not apply.
     */
    fun startFromCallIn(context: Context) {
        val why = when {
            OpenHeadunitBridge.screenOpen() || OpenHeadunitBridge.sessionActive() -> "CarPlay is already open (it takes the call)"
            CarPlayLauncher.attachedIphone(context) != null -> "an iPhone is plugged in (USB)"
            androidAutoRunning(context) -> "Android Auto is running"
            else -> null
        }
        if (why != null) {
            AppLog.i("CarPlay call-in: not starting a new CarPlay screen: $why")
            return
        }
        lastStartAt = SystemClock.elapsedRealtime()
        CarPlayLauncher.openWireless(context, "the iPhone called in over the car's Bluetooth")
    }

    /**
     * TopWay's Bluetooth app says a phone connected to the car's module (its broadcast names the
     * module, not the phone, so the phone is known by address only). It also answers every link
     * query the app sends (home, boot, CarPlay's link watch) with the same broadcast, so only a
     * change counts: not linked before, or another phone.
     *
     * Android Bluetooth route: the chosen iPhone joining the car's Bluetooth is the driver getting
     * in, so CarPlay starts (DiPlay then reaches the same iPhone over Android's Bluetooth).
     *
     * Module route: any phone starts an attempt, so every paired iPhone gets CarPlay; the
     * automatic-start limit stops the attempts for a phone that never reaches a session.
     */
    private val moduleLinkReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val bt = com.andrerinas.openheadunit.connection.carkey.topway.TopwayBluetooth
            val action = intent.getIntExtra(bt.EXTRA_ACTION, 0)
            if (action == bt.LINK_DISCONNECTED) {
                moduleLinked = false
                return
            }
            if (action != bt.LINK_CONNECTED) return
            val address = intent.getStringExtra(bt.EXTRA_BT_ADDRESS)
            intent.getStringExtra(bt.EXTRA_BT_NAME)?.takeIf { it.isNotBlank() }?.let { carBluetoothName = it }
            val news = !moduleLinked || !sameAddress(address, moduleLinkedAddress)
            if (news && !moduleLinked) AppLog.i("CarPlay timing: phone on the car's Bluetooth %.1f s after the unit started"
                .format(SystemClock.elapsedRealtime() / 1000.0))
            moduleLinked = true
            moduleLinkedAddress = address
            moduleLinkAddress = address
            if (!news) return
            val app = context.applicationContext
            if (route(app) == Route.ANDROID_BLUETOOTH) {
                if (!CarPlaySettings.wireless(app)) return
                val chosen = CarPlaySettings.iphoneAddress(app)
                if (chosen != null && !sameAddress(address, chosen)) return // another phone, or the address is unknown
                if (chosen != null && chosenIphone(app) != null) {
                    maybeStart(app, "the iPhone connected to the car's Bluetooth")
                    return
                }
                // No iPhone paired with the head unit's own Bluetooth yet (or it lost that pairing):
                // ask this phone to pair, if it is an iPhone; the driver approves the pop-ups.
                if (autoStart(app)) IphoneAutoPair.offer(app, address) {
                    maybeStart(app, "the iPhone was just paired with the head unit")
                }
                return
            }
            // Open Headunit 3XO (2.6.3): any phone on the car's Bluetooth starts an attempt, so every paired
            // iPhone gets CarPlay (the driver's choice). 2.6.2 started only for the phone of the last session,
            // but TopWay's broadcast names no address, "" was saved, and every phone, the driver's own iPhone
            // included, counted as another: CarPlay never started by itself. A phone with no CarPlay (an
            // Android phone) uses up the automatic-start limit ([MAX_AUTO_MISSES]) and is left alone.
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
        resumeWanted = true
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
        if (resumeWanted) {
            resumeWanted = false
        } else if (sessionEndedAt != 0L && now - sessionEndedAt < QUIET_AFTER_SESSION_MS) {
            AppLog.i("CarPlay wireless: not starting ($reason): a CarPlay session ended moments ago")
            return
        }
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
