package com.andrerinas.openheadunit.main.horizon

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.Looper
import android.view.View
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.carplay.CarPlayLauncher
import com.andrerinas.openheadunit.carplay.CarPlaySession
import com.andrerinas.openheadunit.carplay.CarPlayWireless
import com.andrerinas.openheadunit.connection.CommManager

/**
 * One smart button on the Horizon home: it follows the phone in the car.
 *  - an iPhone (plugged in, on the car's Bluetooth as CarPlay's iPhone, or projecting): CarPlay;
 *  - an Android phone (plugged in, or another phone on the car's Bluetooth), or Android Auto running:
 *    Android Auto, and CarPlay only if an iPhone is there too;
 *  - nobody: CarPlay, the driver's usual phone.
 * Checked every two seconds and on resume: a few cheap lookups, no listeners to leak.
 */
class HorizonPhones(private val root: View) {
    private val context: Context = root.context
    private val main = Handler(Looper.getMainLooper())
    var night: Boolean = true

    private val tick = object : Runnable {
        override fun run() { refresh(); main.postDelayed(this, 2_000L) }
    }

    fun start() { refresh(); main.postDelayed(tick, 2_000L) }
    fun stop() = main.removeCallbacks(tick)

    fun refresh() {
        val aaRunning = runCatching {
            App.provide(context).commManager.connectionState.value !is CommManager.ConnectionState.Disconnected
        }.getOrDefault(false)
        val btPhone = CarPlayWireless.carBluetoothPhone()
        val iphone = CarPlaySession.active.value || CarPlayLauncher.attachedIphone(context) != null ||
            (btPhone != null && CarPlayWireless.isCarPlayPhone(context, btPhone))
        val android = aaRunning || androidPhonePlugged() || (btPhone != null && !CarPlayWireless.isCarPlayPhone(context, btPhone))
        val showAa = android
        val showCarPlay = iphone || !android
        root.findViewById<View>(R.id.horizon_aa_slot)?.visibility = if (showAa) View.VISIBLE else View.GONE
        root.findViewById<View>(R.id.carplay_card)?.visibility = if (showCarPlay) View.VISIBLE else View.GONE
        root.findViewById<View>(R.id.horizon_status_row)?.visibility = if (showCarPlay) View.VISIBLE else View.INVISIBLE
    }

    /** A plugged-in phone that is not an iPhone: Apple's vendor id aside, a device with a phone-like interface (MTP/vendor). */
    private fun androidPhonePlugged(): Boolean = runCatching {
        val usb = context.getSystemService(Context.USB_SERVICE) as UsbManager
        usb.deviceList.values.any { d ->
            d.vendorId != APPLE && (0 until d.interfaceCount).any {
                val cls = d.getInterface(it).interfaceClass
                cls == UsbConstants.USB_CLASS_STILL_IMAGE || cls == UsbConstants.USB_CLASS_VENDOR_SPEC
            }
        }
    }.getOrDefault(false)

    private companion object { const val APPLE = 0x05AC }
}
