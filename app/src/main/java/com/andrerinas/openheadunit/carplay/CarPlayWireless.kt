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

    private const val PREFS = "carplay_launcher"
    private const val KEY_AUTO_START = "wireless_auto_start"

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

    /** Wireless is on and an iPhone is chosen: a wireless start can be tried. */
    fun configured(context: Context): Boolean =
        CarPlaySettings.wireless(context) && CarPlaySettings.iphoneAddress(context) != null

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
        main.postDelayed({ startIfIphoneAlreadyConnected(app) }, LAUNCH_CHECK_DELAY_MS)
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
            if (iphone != null && isConnected(iphone)) {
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
        lastStartAt = now
        AppLog.i("CarPlay wireless: starting, $reason")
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
