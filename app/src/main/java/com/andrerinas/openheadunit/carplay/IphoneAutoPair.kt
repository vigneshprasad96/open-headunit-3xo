package com.andrerinas.openheadunit.carplay

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.ToastUtils
import com.shilapi.xcertplay.CarPlaySettings

/**
 * Pairs the iPhone with the head unit's own Bluetooth by itself, starting from the car's Bluetooth.
 *
 * Wireless CarPlay over the unit's Android Bluetooth needs the iPhone paired with it, and the iPhone
 * never lists the unit (see [IphonePairingDialog]). But when the car's module links a phone, TopWay's
 * broadcast carries that phone's address, and an iPhone has the same address on both radios. So
 * Android can ask that iPhone to pair directly, with no searching and no Settings > Bluetooth page
 * open: the iPhone shows a pairing pop-up and Android its own confirmation, and the driver taps Pair
 * on both. Once paired, the iPhone is chosen for CarPlay, its calls and music are kept on the car
 * ([AndroidSideProfiles]), and CarPlay starts.
 *
 * Before any pop-up, a service lookup (SDP, which needs no pairing) checks that the phone is an
 * iPhone: it lists the iAP2 service CarPlay uses, or its name says iPhone. An Android phone on the
 * car's Bluetooth is therefore never asked, and the lookup also proves Android's Bluetooth reaches
 * the iPhone at all. A phone that declines is asked at most [MAX_TRIES] times, not on every drive;
 * pairing by hand (Settings > Apple CarPlay > iPhone) always works.
 */
@SuppressLint("MissingPermission")
object IphoneAutoPair {

    private const val PREFS = "carplay_auto_pair"
    private const val MAX_TRIES = 2
    private const val SDP_WAIT_MS = 15_000L
    private const val BOND_WAIT_MS = 90_000L
    private const val ENABLE_WAIT_MS = 5_000L
    private const val SEARCH_MS = 1_000L

    /** The iPhone's CarPlay (iAP2) Bluetooth service, the one DiPlay connects to. */
    private val IAP2 = ParcelUuid.fromString("00000000-deca-fade-deca-deafdecacafe")

    private val main = Handler(Looper.getMainLooper())
    private var busy = false
    private var enabling = false
    private var receiver: BroadcastReceiver? = null
    private var pendingTimeout: Runnable? = null

    /**
     * The car's module just linked the phone at [address] and no iPhone is paired with the unit's own
     * Bluetooth for CarPlay: if it is an iPhone, ask it to pair, then call [onChosen]. Main thread.
     */
    fun offer(context: Context, address: String?, onChosen: () -> Unit) {
        val app = context.applicationContext
        val mac = canonical(address) ?: return
        if (busy) return
        val adapter = CarPlayWireless.adapter(app) ?: run {
            AppLog.i("CarPlay auto-pair: no Android Bluetooth on this unit")
            return
        }
        if (!runCatching { adapter.isEnabled }.getOrDefault(false)) {
            if (enabling) return
            @Suppress("DEPRECATION")
            val switching = runCatching { adapter.enable() }.getOrDefault(false)
            AppLog.i("CarPlay auto-pair: turning the head unit's own Bluetooth on: $switching")
            if (!switching) return
            enabling = true
            main.postDelayed({ enabling = false; offer(app, mac, onChosen) }, ENABLE_WAIT_MS)
            return
        }
        val device = runCatching { adapter.getRemoteDevice(mac) }.getOrNull() ?: return
        if (device.bondState == BluetoothDevice.BOND_BONDED) {
            if (isIphone(device, device.uuids?.toList())) {
                AppLog.i("CarPlay auto-pair: ${CarPlayWireless.name(device)} is already paired with the head unit")
                choose(app, device, onChosen)
            }
            return
        }
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean("not_iphone_$mac", false)) return
        val tries = prefs.getInt("tries_$mac", 0)
        if (tries >= MAX_TRIES) {
            AppLog.i("CarPlay auto-pair: $mac was asked $tries times already; pair it by hand in Settings › Apple CarPlay › iPhone")
            return
        }
        busy = true
        lookUp(app, adapter, device, onChosen)
    }

    /** Step 1: what services the phone offers (and its name), without pairing. */
    private fun lookUp(app: Context, adapter: BluetoothAdapter, device: BluetoothDevice, onChosen: () -> Unit) {
        val timeout = Runnable {
            AppLog.i("CarPlay auto-pair: ${device.address} did not answer the service lookup over the head unit's Bluetooth")
            countTry(app, device)
            finish(app)
        }
        listen(app, IntentFilter(BluetoothDevice.ACTION_UUID)) { intent ->
            val found = intent.device() ?: return@listen
            if (!found.address.equals(device.address, ignoreCase = true)) return@listen
            val uuids = intent.uuids() ?: return@listen // a cached empty answer may come first
            main.removeCallbacks(timeout)
            stopListening(app)
            val name = CarPlayWireless.name(found)
            if (!isIphone(found, uuids)) {
                AppLog.i("CarPlay auto-pair: $name on the car's Bluetooth is not an iPhone; not asking it")
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("not_iphone_${device.address}", true).apply()
                finish(app)
                return@listen
            }
            pair(app, adapter, found, onChosen)
        }
        runCatching { adapter.cancelDiscovery() }
        val asked = runCatching { device.fetchUuidsWithSdp() }.getOrDefault(false)
        AppLog.i("CarPlay auto-pair: looking up ${device.address} (the phone on the car's Bluetooth): $asked")
        if (!asked) {
            finish(app)
            return
        }
        wait(timeout, SDP_WAIT_MS)
    }

    /**
     * Step 2: the pairing request; the iPhone and the head unit each show a pop-up to approve.
     *
     * Android shows its own confirmation as a dialog only when a Bluetooth search ran in the last
     * minute (Settings' LocalBluetoothPreferences.shouldShowDialogInForeground); otherwise it only
     * posts a notification, which this unit's home screen may never show, and the pairing would run
     * out. So a one-second search runs first, as when pairing by hand.
     */
    private fun pair(app: Context, adapter: BluetoothAdapter, device: BluetoothDevice, onChosen: () -> Unit) {
        val searched = runCatching { adapter.startDiscovery() }.getOrDefault(false)
        val ask = Runnable {
            runCatching { adapter.cancelDiscovery() }
            request(app, device, onChosen)
        }
        if (searched) wait(ask, SEARCH_MS) else ask.run()
    }

    private fun request(app: Context, device: BluetoothDevice, onChosen: () -> Unit) {
        countTry(app, device)
        val name = CarPlayWireless.name(device)
        val timeout = Runnable {
            AppLog.i("CarPlay auto-pair: pairing with $name was not approved in time")
            finish(app)
        }
        listen(app, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)) { intent ->
            val found = intent.device() ?: return@listen
            if (!found.address.equals(device.address, ignoreCase = true)) return@listen
            val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
            val previous = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.BOND_NONE)
            AppLog.i("CarPlay auto-pair: bond state $previous -> $state for $name")
            when {
                state == BluetoothDevice.BOND_BONDED -> {
                    main.removeCallbacks(timeout)
                    finish(app)
                    choose(app, found, onChosen)
                }
                state == BluetoothDevice.BOND_NONE && previous == BluetoothDevice.BOND_BONDING -> {
                    main.removeCallbacks(timeout)
                    finish(app)
                    toast(app, app.getString(R.string.cpw_autopair_not_done))
                }
            }
        }
        val started = runCatching { device.createBond() }.getOrDefault(false)
        AppLog.i("CarPlay auto-pair: asking $name to pair with the head unit: $started")
        if (!started) {
            finish(app)
            return
        }
        toast(app, app.getString(R.string.cpw_autopair_approve))
        wait(timeout, BOND_WAIT_MS)
    }

    private fun choose(app: Context, device: BluetoothDevice, onChosen: () -> Unit) {
        val name = CarPlayWireless.name(device)
        CarPlaySettings.setIphone(app, device.address, name)
        CarPlayWireless.resetAutoMisses(app)
        AndroidSideProfiles.keepOnCar(app, device.address)
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("tries_${device.address}").apply()
        AppLog.i("CarPlay auto-pair: $name chosen for wireless CarPlay")
        toast(app, app.getString(R.string.cpw_pair_chosen, name))
        onChosen()
    }

    private fun isIphone(device: BluetoothDevice, uuids: List<ParcelUuid>?): Boolean {
        if (uuids?.any { it == IAP2 } == true) return true
        val name = runCatching { device.name }.getOrNull().orEmpty()
        return name.contains("iPhone", ignoreCase = true) || name.contains("iPad", ignoreCase = true)
    }

    private fun countTry(app: Context, device: BluetoothDevice) {
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putInt("tries_${device.address}", prefs.getInt("tries_${device.address}", 0) + 1).apply()
    }

    private fun listen(app: Context, filter: IntentFilter, onIntent: (Intent) -> Unit) {
        stopListening(app)
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = onIntent(intent)
        }
        // Sent by the Bluetooth process, not this app.
        ContextCompat.registerReceiver(app, r, filter, ContextCompat.RECEIVER_EXPORTED)
        receiver = r
    }

    private fun stopListening(app: Context) {
        receiver?.let { runCatching { app.unregisterReceiver(it) } }
        receiver = null
    }

    private fun wait(timeout: Runnable, millis: Long) {
        pendingTimeout = timeout
        main.postDelayed(timeout, millis)
    }

    private fun finish(app: Context) {
        stopListening(app)
        pendingTimeout?.let(main::removeCallbacks)
        pendingTimeout = null
        busy = false
    }

    /** "AA:BB:CC:DD:EE:FF" from TopWay's address, whatever its separators and case; null if it is not one. */
    fun canonical(address: String?): String? {
        val hex = address?.filter { it.isLetterOrDigit() }?.uppercase() ?: return null
        if (hex.length != 12 || hex.any { it !in '0'..'9' && it !in 'A'..'F' }) return null
        if (hex == "000000000000") return null
        return hex.chunked(2).joinToString(":")
    }

    private fun toast(app: Context, text: String) =
        ToastUtils.showToast(app, text, Toast.LENGTH_LONG, force = true)

    private fun Intent.device(): BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33) {
        getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
    } else {
        @Suppress("DEPRECATION")
        getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
    }

    private fun Intent.uuids(): List<ParcelUuid>? = if (Build.VERSION.SDK_INT >= 33) {
        getParcelableArrayExtra(BluetoothDevice.EXTRA_UUID, ParcelUuid::class.java)?.toList()
    } else {
        @Suppress("DEPRECATION")
        getParcelableArrayExtra(BluetoothDevice.EXTRA_UUID)?.filterIsInstance<ParcelUuid>()
    }
}
