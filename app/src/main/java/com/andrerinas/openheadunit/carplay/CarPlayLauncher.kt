package com.andrerinas.openheadunit.carplay

import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.widget.Toast
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.main.SettingsActivity
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.ToastUtils
import com.shilapi.xcertplay.CarPlayHostActivity
import com.shilapi.xcertplay.CarPlaySettings
import com.shilapi.xcertplay.OpenHeadunitBridge

/**
 * Open Headunit's side of Apple CarPlay. The CarPlay stack itself is DiPlay (carplay/engine and
 * carplay/ui); this object decides when its screen opens and sets it up for the car.
 *
 * An Android phone goes to Android Auto as before. An iPhone (Apple's USB vendor id) opens the
 * CarPlay screen over USB. Wireless CarPlay ([CarPlayWireless]) is the driver's choice in Settings:
 * it needs the iPhone paired with the unit's Android Bluetooth, since the TopWay module that carries
 * the car's calls and music cannot be reached by apps. A plugged-in iPhone always uses USB.
 */
object CarPlayLauncher {

    const val APPLE_VENDOR_ID = 0x05AC
    private const val IDENTITY_ASSET = "offline-mfi/identity.pk8"
    private const val PREFS = "carplay_launcher"
    private const val KEY_CAR_DEFAULTS = "car_defaults_version"
    /**
     * 2: USB default mode, setup guide seen. 3: the car's name instead of DiPlay's and BYD's.
     * 4: echo cancellation on CarPlay calls, which now play on the media speakers.
     * 6: wireless joins over Wi-Fi Direct (no hotspot to set up) instead of DiPlay's car hotspot.
     */
    private const val CAR_DEFAULTS_VERSION = 8

    /** USB device ids already handed to CarPlay. A re-plug gets a new id and opens CarPlay again. */
    private val handledDeviceIds = HashSet<Int>()

    fun isIphone(device: UsbDevice?): Boolean = device?.vendorId == APPLE_VENDOR_ID

    /** False when the APK was built without the accessory identity (see carplay/README.md). */
    fun hasIdentity(context: Context): Boolean =
        runCatching { context.assets.open(IDENTITY_ASSET).use { true } }.getOrDefault(false)

    /** An iPhone on one of the unit's USB ports, if any. */
    fun attachedIphone(context: Context): UsbDevice? = runCatching {
        (context.getSystemService(Context.USB_SERVICE) as? UsbManager)?.deviceList?.values?.firstOrNull(::isIphone)
    }.getOrNull()

    /**
     * Writes the car's choices into CarPlay's settings once, before CarPlay first opens: USB until
     * the driver sets up wireless, Wi-Fi Direct for wireless, the driving side from Open Headunit's
     * settings, and the car's name where the CarPlay stack would name itself. The driver can change
     * the CarPlay ones in Settings later.
     */
    fun applyCarDefaultsOnce(context: Context, rightHandDrive: Boolean) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val applied = prefs.getInt(KEY_CAR_DEFAULTS, 0)
        if (applied >= CAR_DEFAULTS_VERSION) return
        if (applied < 3) OpenHeadunitBridge.applyCarDefaults(
            context, rightHandDrive,
            manufacturer = context.getString(R.string.carplay_car_make),
            model = context.getString(R.string.carplay_car_model),
            carIconLabel = context.getString(R.string.carplay_car_icon_label),
        )
        if (applied < 4) OpenHeadunitBridge.applyCallDefaults(context)
        // v5: the car's Bluetooth lets go of the iPhone during CarPlay, so CarPlay calls are heard.
        if (applied < 5) CarPlaySession.setDropBluetoothDuringCarPlay(context, true)
        // v6: no build before this one let the driver pick a wireless network, so nothing is overridden.
        if (applied < 6) CarPlaySettings.setWifiMode(context, CarPlaySettings.WifiMode.WIFI_DIRECT)
        // v8: 2.6.1's v7 renamed the saved car hotspot m3xo -> m2xo by mistake (the driver keeps m3xo). Undo that
        // rename once, only where it happened; a name the driver typed in since is left alone.
        if (applied < 8 && CarPlaySettings.hotspotName(context) == "m2xo") {
            val error = CarPlaySettings.setHotspot(context, "m3xo", CarPlaySettings.hotspotPassword(context))
            AppLog.i("CarPlay: car hotspot name m2xo -> m3xo (undoing 2.6.1) ${error ?: "saved"}")
        }
        prefs.edit().putInt(KEY_CAR_DEFAULTS, CAR_DEFAULTS_VERSION).apply()
        AppLog.i("CarPlay: car defaults applied (rightHandDrive=$rightHandDrive, wireless over Wi-Fi Direct when chosen)")
    }

    /** Opens the CarPlay screen for an iPhone that was just plugged in. */
    fun onIphoneAttached(context: Context, device: UsbDevice, source: String) {
        synchronized(handledDeviceIds) {
            if (!handledDeviceIds.add(device.deviceId)) {
                AppLog.i("CarPlay: ${device.deviceName} already handed over ($source)")
                return
            }
        }
        if (OpenHeadunitBridge.screenOpen()) {
            // The iPhone re-enumerates once while it switches to CarPlay mode: the screen already
            // connecting to it needs nothing, and opening it again would pull it over the home.
            AppLog.i("CarPlay: iPhone ${device.deviceName} back on USB; the CarPlay screen is already open ($source)")
            return
        }
        AppLog.i("CarPlay: iPhone ${device.deviceName} (pid 0x%04X) attached, opening CarPlay ($source)".format(device.productId))
        open(context, device)
    }

    /** An unplugged iPhone: the next time it is plugged in counts as new, even with the same USB id. */
    fun forget(device: UsbDevice) {
        synchronized(handledDeviceIds) { handledDeviceIds.remove(device.deviceId) }
    }

    /** The service's USB scan: opens CarPlay for an iPhone left plugged in across a boot or restart. */
    fun scanForIphone(context: Context, attached: Collection<UsbDevice>): Boolean {
        val iphone = attached.firstOrNull(::isIphone) ?: return false
        onIphoneAttached(context, iphone, "USB scan")
        return true
    }

    /**
     * A tap on the home's CarPlay card: back to CarPlay while it runs, CarPlay over USB for a
     * plugged-in iPhone, wireless CarPlay when that is set up, and otherwise only a note ("No device
     * found", or where to set up wireless). False when nothing opened.
     */
    fun connect(context: Context): Boolean {
        if (OpenHeadunitBridge.screenOpen() || OpenHeadunitBridge.sessionActive()) {
            OpenHeadunitBridge.showScreen(context)
            return true
        }
        val iphone = attachedIphone(context)
        if (iphone != null) {
            synchronized(handledDeviceIds) { handledDeviceIds.add(iphone.deviceId) }
            AppLog.i("CarPlay: card tapped, opening CarPlay over USB for ${iphone.deviceName}")
            open(context, iphone)
            return true
        }
        if (CarPlayWireless.configured(context)) {
            AppLog.i("CarPlay: card tapped, starting wireless CarPlay")
            return openWireless(context, "the CarPlay card was tapped")
        }
        AppLog.i("CarPlay: card tapped with no iPhone attached and wireless not set up")
        val note = if (CarPlaySettings.wireless(context)) R.string.cpw_choose_iphone_first else R.string.no_device_found
        ToastUtils.showToast(context, context.getString(note), Toast.LENGTH_SHORT, force = true)
        return false
    }

    /**
     * Opens the CarPlay screen to connect wirelessly to the chosen iPhone. It waits on its connecting
     * screen (with the Home button) until the iPhone joins; the driver can go home meanwhile.
     */
    fun openWireless(context: Context, reason: String): Boolean {
        if (OpenHeadunitBridge.screenOpen() || OpenHeadunitBridge.sessionActive()) {
            AppLog.i("CarPlay: wireless start ($reason) skipped, CarPlay is already open")
            return false
        }
        if (!CarPlayWireless.configured(context)) {
            AppLog.w("CarPlay: wireless start ($reason) without a chosen iPhone or Bluetooth route")
            return false
        }
        CarPlayWireless.applyRoute(context)
        CarPlaySettings.setNextStartWireless(context, true)
        AppLog.i("CarPlay: opening wireless CarPlay ($reason)")
        WifiJoinLog.attemptStarted(context, reason)
        open(context, null)
        return true
    }

    /** Opens the CarPlay screen; with [device], it connects to that iPhone over USB at once. */
    fun open(context: Context, device: UsbDevice? = null) {
        if (!hasIdentity(context)) {
            AppLog.w("CarPlay: this build has no accessory identity; the CarPlay screen will report it")
        }
        val intent = Intent(context, CarPlayHostActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (device != null) {
            // The same shape as the system's attach intent, which the CarPlay screen reads to choose USB.
            intent.action = UsbManager.ACTION_USB_DEVICE_ATTACHED
            intent.putExtra(UsbManager.EXTRA_DEVICE, device)
        }
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            AppLog.e("CarPlay: could not open the CarPlay screen: ${e.message}")
        }
    }

    /** Head Unit Settings on its Apple CarPlay tab. */
    fun settingsIntent(context: Context): Intent =
        Intent(context, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_SECTION, SettingsActivity.SECTION_CARPLAY)

    fun openSettings(context: Context) {
        try {
            context.startActivity(settingsIntent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        } catch (e: Exception) {
            AppLog.e("CarPlay: could not open CarPlay settings: ${e.message}")
        }
    }
}
