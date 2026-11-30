package com.andrerinas.openheadunit.carplay

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.Context
import com.andrerinas.openheadunit.utils.AppLog

/**
 * Keeps an iPhone's calls and music on the car's own Bluetooth when it is also paired with the
 * unit's Android Bluetooth for wireless CarPlay.
 *
 * That second pairing is only for CarPlay's start: DiPlay opens its own channel to the iPhone over
 * it, which is not a Bluetooth profile. But a paired iPhone also offers the Android side its calls
 * and music, and on this unit a call that lands on Android's Bluetooth is not heard (only the
 * module's calls reach the car's speakers, see TopwayBluetooth). So for that iPhone the Android
 * side's car roles (hands-free, music, media controls, phonebook, messages) are switched off, which
 * makes Android refuse those links, and any that are up are disconnected.
 *
 * Hidden API on this unit's Android 8.1: the client roles are hidden profiles (11, 12, 16, 17, 18)
 * and `setPriority` / `disconnect` are hidden methods of their proxies. Best effort: every step is
 * logged, and a refusal changes nothing else.
 */
@SuppressLint("MissingPermission")
object AndroidSideProfiles {

    /** Hidden `BluetoothProfile` ids of the roles a head unit plays, with a plain name for the log. */
    private val ROLES = linkedMapOf(
        16 to "calls (hands-free)",     // HEADSET_CLIENT
        11 to "music (A2DP sink)",      // A2DP_SINK
        12 to "media controls",         // AVRCP_CONTROLLER
        17 to "phonebook",              // PBAP_CLIENT
        18 to "messages",               // MAP_CLIENT
    )

    /** `BluetoothProfile.PRIORITY_OFF` / `CONNECTION_POLICY_FORBIDDEN`. */
    private const val OFF = 0

    /** Switches the Android side's car roles off for the iPhone at [address]. Asynchronous. */
    fun keepOnCar(context: Context, address: String?) {
        if (address.isNullOrBlank()) return
        val app = context.applicationContext
        val adapter = CarPlayWireless.adapter(app) ?: return
        val device = runCatching { adapter.getRemoteDevice(address.uppercase()) }.getOrNull() ?: return
        val who = CarPlayWireless.name(device)
        for ((profile, role) in ROLES) {
            val asked = runCatching {
                adapter.getProfileProxy(app, object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(id: Int, proxy: BluetoothProfile) {
                        val result = runCatching { switchOff(proxy, device) }.getOrElse { "failed: ${it.javaClass.simpleName}" }
                        AppLog.i("CarPlay wireless: Android Bluetooth $role for $who kept off ($result)")
                        runCatching { adapter.closeProfileProxy(id, proxy) }
                    }

                    override fun onServiceDisconnected(id: Int) {}
                }, profile)
            }.getOrDefault(false)
            if (!asked) AppLog.i("CarPlay wireless: Android Bluetooth has no $role role here")
        }
    }

    private fun switchOff(proxy: BluetoothProfile, device: BluetoothDevice): String {
        val type = proxy.javaClass
        // Android 10+ calls it setConnectionPolicy; this unit's 8.1 has setPriority.
        val policy = sequenceOf("setConnectionPolicy", "setPriority").firstNotNullOfOrNull { name ->
            runCatching {
                type.getMethod(name, BluetoothDevice::class.java, Int::class.javaPrimitiveType)
                    .invoke(proxy, device, OFF) as? Boolean
            }.getOrNull()?.let { "$name=$it" }
        } ?: "no policy method"
        val state = runCatching { proxy.getConnectionState(device) }.getOrDefault(-1)
        val dropped = if (state == BluetoothProfile.STATE_CONNECTED || state == BluetoothProfile.STATE_CONNECTING) {
            runCatching {
                type.getMethod("disconnect", BluetoothDevice::class.java).invoke(proxy, device) as? Boolean
            }.getOrNull().let { ", was connected, disconnect=$it" }
        } else {
            ""
        }
        return policy + dropped
    }
}
