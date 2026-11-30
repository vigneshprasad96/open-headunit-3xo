package com.andrerinas.openheadunit.carplay

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.ToastUtils
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.shilapi.xcertplay.CarPlaySettings

/**
 * Choosing the iPhone for wireless CarPlay, and pairing it with the unit's *Android* Bluetooth.
 *
 * The iPhone is usually already paired with the TopWay module (the car's name and PIN in TopWay's
 * Bluetooth app). That pairing is of no use here: apps cannot reach the module. Wireless CarPlay
 * starts over Android's Bluetooth, so the iPhone needs a second pairing, with Android.
 *
 * [choose] lists what Android has paired (iPhones first) and offers to pair a new one. [pair]
 * searches from the unit's side, because the iPhone does not list the unit: iOS shows car kits,
 * headphones and keyboards in Settings > Bluetooth, not an Android device like this unit's own
 * Bluetooth (a car test confirmed it: the unit's name never appeared on the iPhone). The driver
 * opens Settings > Bluetooth on the iPhone (which makes the iPhone visible), taps it here, and
 * confirms the code on both screens. The dialog names the unit's own Bluetooth so the driver can
 * tell it from the car's, and makes it visible meanwhile where Android allows, so a pairing
 * started from the iPhone is taken too. Once chosen, the iPhone's calls and music are kept on the
 * car's Bluetooth ([AndroidSideProfiles]). The Android Bluetooth settings are one button away.
 */
@SuppressLint("MissingPermission")
class IphonePairingDialog(private val activity: Activity, private val onChosen: () -> Unit) {

    private val adapter = CarPlayWireless.adapter(activity)
    private val devices = mutableListOf<BluetoothDevice>()
    private val labels = mutableListOf<String>()
    private var listAdapter: ArrayAdapter<String>? = null
    private var status: TextView? = null
    private var dialog: AlertDialog? = null
    private var pairing: BluetoothDevice? = null
    private var registered = false

    /** The iPhone row: Android's paired devices to choose from, and "Pair a new iPhone". */
    fun choose() {
        if (adapter == null) {
            toast(R.string.cpw_pair_no_bluetooth)
            return
        }
        val bonded = CarPlayWireless.bonded(activity)
        if (bonded.isEmpty()) {
            pair()
            return
        }
        val chosen = CarPlaySettings.iphoneAddress(activity)
        val names = bonded.map { CarPlayWireless.name(it) } + activity.getString(R.string.cpw_pair_new)
        val checked = bonded.indexOfFirst { it.address.equals(chosen, ignoreCase = true) }
        MaterialAlertDialogBuilder(activity, R.style.DarkAlertDialog)
            .setTitle(R.string.cpw_iphone)
            .setSingleChoiceItems(names.toTypedArray(), checked) { d, index ->
                d.dismiss()
                if (index < bonded.size) select(bonded[index]) else pair()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Searches for the iPhone from the unit's side and pairs it with Android's Bluetooth. */
    fun pair() {
        val a = adapter ?: run { toast(R.string.cpw_pair_no_bluetooth); return }
        if (!hasSearchPermission()) {
            requestSearchPermission()
            toast(R.string.cpw_pair_allow_permission)
            return
        }
        if (!a.isEnabled) {
            @Suppress("DEPRECATION")
            val switching = runCatching { a.enable() }.getOrDefault(false)
            if (!switching) {
                runCatching { activity.startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
                return
            }
            toast(R.string.cpw_pair_turning_on)
        }
        val density = activity.resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val ownName = runCatching { a.name }.getOrNull()?.takeIf { it.isNotBlank() }
        root.addView(TextView(activity).apply {
            text = buildString {
                if (ownName != null) append(activity.getString(R.string.cpw_pair_own_name, ownName)).append(' ')
                append(activity.getString(R.string.cpw_pair_instructions))
            }
            setTextColor(0xFFE6E8EE.toInt())
            textSize = 15f
        })
        status = TextView(activity).apply {
            setTextColor(0xFF9AA4B2.toInt())
            textSize = 13f
            setPadding(0, pad / 2, 0, pad / 4)
        }
        root.addView(status)
        listAdapter = ArrayAdapter(activity, android.R.layout.simple_list_item_1, labels)
        val list = ListView(activity).apply {
            adapter = listAdapter
            setOnItemClickListener { _, _, position, _ -> devices.getOrNull(position)?.let(::onTapped) }
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (220 * density).toInt()))

        val d = MaterialAlertDialogBuilder(activity, R.style.DarkAlertDialog)
            .setTitle(R.string.cpw_pair_title)
            .setView(root)
            .setPositiveButton(R.string.cpw_pair_search_again, null)
            .setNeutralButton(R.string.cpw_pair_bt_settings, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        d.setOnShowListener {
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { search() }
            d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                runCatching { activity.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                    .onFailure { toast(R.string.cpw_pair_no_bt_settings) }
            }
        }
        d.setOnDismissListener { stop() }
        dialog = d
        register()
        CarPlayWireless.bonded(activity).filter(CarPlayWireless::looksLikeIphone).forEach(::addDevice)
        d.show()
        makeVisible(a)
        search()
    }

    /**
     * Lets the iPhone find the unit too while the dialog is open, where this Android allows it
     * without asking (hidden `setScanMode`, free to call on the unit's Android 8.1). The iPhone may
     * still hide the unit (see the class notes); searching from here does not depend on this.
     */
    private fun makeVisible(a: BluetoothAdapter) {
        val visible = runCatching {
            BluetoothAdapter::class.java.getMethod("setScanMode", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(a, BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE, VISIBLE_SECONDS) as? Boolean
        }.getOrElse { null }
        AppLog.i("CarPlay pairing: own Bluetooth \"${runCatching { a.name }.getOrNull()}\" visible for ${VISIBLE_SECONDS}s: $visible")
    }

    private fun search() {
        val a = adapter ?: return
        pairing = null
        runCatching { if (a.isDiscovering) a.cancelDiscovery() }
        val started = runCatching { a.startDiscovery() }.getOrDefault(false)
        setStatus(if (started) R.string.cpw_pair_searching else R.string.cpw_pair_search_failed)
        AppLog.i("CarPlay pairing: search started=$started")
    }

    private fun onTapped(device: BluetoothDevice) {
        val a = adapter ?: return
        runCatching { a.cancelDiscovery() }
        if (device.bondState == BluetoothDevice.BOND_BONDED) {
            select(device)
            dialog?.dismiss()
            return
        }
        pairing = device
        val started = runCatching { device.createBond() }.getOrDefault(false)
        AppLog.i("CarPlay pairing: createBond with ${CarPlayWireless.name(device)} started=$started")
        status?.text = activity.getString(
            if (started) R.string.cpw_pair_pairing else R.string.cpw_pair_failed, CarPlayWireless.name(device))
    }

    private fun select(device: BluetoothDevice) {
        val name = CarPlayWireless.name(device)
        CarPlaySettings.setIphone(activity, device.address, name)
        CarPlayWireless.resetAutoMisses(activity)
        AndroidSideProfiles.keepOnCar(activity, device.address)
        AppLog.i("CarPlay: iPhone for wireless CarPlay chosen: $name")
        ToastUtils.showToast(activity, activity.getString(R.string.cpw_pair_chosen, name), Toast.LENGTH_LONG, force = true)
        onChosen()
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothDevice.ACTION_FOUND -> device(intent)?.let(::addDevice)
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED ->
                    if (pairing == null) setStatus(if (devices.isEmpty()) R.string.cpw_pair_none_found else R.string.cpw_pair_tap_iphone)
                BluetoothAdapter.ACTION_STATE_CHANGED ->
                    if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) == BluetoothAdapter.STATE_ON && pairing == null) search()
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val device = device(intent) ?: return
                    val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
                    val previous = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.BOND_NONE)
                    val target = pairing
                    if (target == null) {
                        // Paired from the iPhone's side while this dialog is open: take it.
                        if (state == BluetoothDevice.BOND_BONDED && CarPlayWireless.looksLikeIphone(device)) {
                            AppLog.i("CarPlay pairing: ${CarPlayWireless.name(device)} paired from the iPhone's side")
                            select(device)
                            dialog?.dismiss()
                        }
                        return
                    }
                    if (!device.address.equals(target.address, ignoreCase = true)) return
                    AppLog.i("CarPlay pairing: bond state $previous -> $state for ${CarPlayWireless.name(device)}")
                    if (state == BluetoothDevice.BOND_BONDED) {
                        pairing = null
                        select(device)
                        dialog?.dismiss()
                    } else if (state == BluetoothDevice.BOND_NONE && previous == BluetoothDevice.BOND_BONDING) {
                        pairing = null
                        status?.text = activity.getString(R.string.cpw_pair_failed, CarPlayWireless.name(device))
                    }
                }
            }
        }
    }

    private fun addDevice(device: BluetoothDevice) {
        if (devices.any { it.address.equals(device.address, ignoreCase = true) }) return
        val name = runCatching { device.name }.getOrNull()
        if (name.isNullOrBlank()) return // the iPhone always sends its name; unnamed entries are noise
        val iphone = CarPlayWireless.looksLikeIphone(device)
        val paired = device.bondState == BluetoothDevice.BOND_BONDED
        val label = if (paired) activity.getString(R.string.cpw_pair_label_paired, name) else name
        val at = if (iphone) devices.count(CarPlayWireless::looksLikeIphone) else devices.size
        devices.add(at, device)
        labels.add(at, label)
        listAdapter?.notifyDataSetChanged()
        if (pairing == null) setStatus(R.string.cpw_pair_tap_iphone)
    }

    private fun device(intent: Intent): BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33) {
        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
    } else {
        @Suppress("DEPRECATION")
        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
    }

    private fun register() {
        if (registered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        }
        ContextCompat.registerReceiver(activity, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        registered = true
    }

    private fun stop() {
        runCatching { adapter?.cancelDiscovery() }
        if (registered) {
            runCatching { activity.unregisterReceiver(receiver) }
            registered = false
        }
    }

    private fun hasSearchPermission(): Boolean = searchPermissions().all {
        ContextCompat.checkSelfPermission(activity, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestSearchPermission() =
        ActivityCompat.requestPermissions(activity, searchPermissions().toTypedArray(), REQUEST_CODE)

    private fun searchPermissions(): List<String> = if (Build.VERSION.SDK_INT >= 31) {
        listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        listOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    private fun setStatus(text: Int) {
        status?.setText(text)
    }

    private fun toast(text: Int) =
        ToastUtils.showToast(activity, activity.getString(text), Toast.LENGTH_LONG, force = true)

    private companion object {
        const val REQUEST_CODE = 0x3C0
        const val VISIBLE_SECONDS = 300
    }
}
