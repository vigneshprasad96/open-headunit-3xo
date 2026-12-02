package com.andrerinas.openheadunit.carplay

import android.annotation.SuppressLint
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.andrerinas.openheadunit.utils.AppLog
import com.shilapi.xcertplay.OpenHeadunitFlags
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Wireless CarPlay started by the iPhone calling the car (experimental).
 *
 * Found in the car: the iPhone lists the car's Bluetooth ("Mahindra") under Settings > General >
 * CarPlay > Other Cars, so the car's Bluetooth module announces CarPlay; but this unit has no
 * module daemon for apps (nothing on 127.0.0.1:3152) and its Android Bluetooth cannot dial the
 * iPhone for real. What may still work is the other direction: when the driver taps the car on the
 * iPhone (or the iPhone reconnects by itself), the iPhone calls the car's CarPlay channel
 * ([CarBluetoothProbe.IAP2_ACCESSORY]), and this unit's Android Bluetooth may hand that call to an
 * app listening on it. This keeps such a listener while the car's-Bluetooth route is chosen, starts
 * CarPlay when the iPhone calls in, and gives DiPlay that link ([CarBluetoothRoute]).
 */
@SuppressLint("MissingPermission")
object IphoneCallIn {

    /** A call the iPhone made is used for at most this long; after that it is closed. */
    private const val PENDING_MS = 60_000L
    private const val RETRY_LISTEN_MS = 30_000L

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var app: Context? = null
    @Volatile private var armed = false
    @Volatile private var server: BluetoothServerSocket? = null
    @Volatile private var thread: Thread? = null
    @Volatile private var pending: BluetoothSocket? = null
    @Volatile private var pendingAt = 0L

    /** Listen for the iPhone while the car's-Bluetooth route is chosen. */
    @Synchronized
    fun arm(context: Context) {
        app = context.applicationContext
        if (armed) return
        armed = true
        thread = Thread(::listenLoop, "carplay-iphone-call-in").apply { isDaemon = true; start() }
        AppLog.i("CarPlay call-in: listening for the iPhone on CarPlay's Bluetooth channel")
    }

    @Synchronized
    fun disarm() {
        if (!armed) return
        armed = false
        runCatching { server?.close() }
        thread?.interrupt()
        takePending()?.let { runCatching { it.close() } }
        AppLog.i("CarPlay call-in: stopped listening")
    }

    private fun listenLoop() {
        while (armed) {
            // Where the module's daemon exists, its route is used instead; nothing to listen for.
            if (ZjSocketRoute.available() || ModuleCarPlayRoute.daemonReachable()) {
                if (!sleep(RETRY_LISTEN_MS)) return
                continue
            }
            val context = app ?: return
            val adapter = CarPlayWireless.adapter(context)
            val listener = adapter?.let(CarBluetoothProbe::listen)
            if (listener == null) {
                AppLog.i("CarPlay call-in: this unit lets no app listen on CarPlay's channel; trying again later")
                if (!sleep(RETRY_LISTEN_MS)) return
                continue
            }
            server = listener
            val socket = try {
                listener.accept()
            } catch (e: Throwable) {
                runCatching { listener.close() }
                if (!armed) return
                AppLog.i("CarPlay call-in: listening ended (${CarBluetoothProbe.describe(e)}); again shortly")
                if (!sleep(2_000L)) return
                continue
            }
            runCatching { listener.close() }
            AppLog.i("CarPlay call-in: the iPhone called in (${runCatching { socket.remoteDevice?.address }.getOrNull()})")
            takePending()?.let { runCatching { it.close() } }
            synchronized(this) {
                pending = socket
                pendingAt = SystemClock.elapsedRealtime()
            }
            main.post { CarPlayWireless.startFromCallIn(context) }
        }
    }

    private fun sleep(millis: Long): Boolean = try {
        Thread.sleep(millis); armed
    } catch (_: InterruptedException) {
        false
    }

    @Synchronized
    private fun takePending(): BluetoothSocket? {
        val socket = pending ?: return null
        pending = null
        if (SystemClock.elapsedRealtime() - pendingAt > PENDING_MS) {
            runCatching { socket.close() }
            return null
        }
        return socket
    }

    /** The iPhone's call for DiPlay: one already made, or the next within [timeoutMillis]. */
    fun awaitCall(timeoutMillis: Long, isCancelled: () -> Boolean, log: (String) -> Unit): OpenHeadunitFlags.ModuleLink {
        app?.let { if (!armed) arm(it) }
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        log("waiting for the iPhone to call in (Settings › General › CarPlay › the car)")
        while (SystemClock.elapsedRealtime() < deadline) {
            if (isCancelled()) throw IOException("Cancelled")
            takePending()?.let { socket ->
                log("the iPhone called in")
                return object : OpenHeadunitFlags.ModuleLink {
                    override val input: InputStream = socket.inputStream
                    override val output: OutputStream = socket.outputStream
                    override fun close() { runCatching { socket.close() } }
                }
            }
            Thread.sleep(200)
        }
        throw IOException("The iPhone did not call in. On the iPhone open Settings › General › CarPlay and tap the car, then try again.")
    }
}

/**
 * The car's-Bluetooth route: through the module's daemon where this unit has one ([ModuleCarPlayRoute]),
 * else by the iPhone calling in ([IphoneCallIn]). The car's own Bluetooth address, which CarPlay must
 * name, comes from the daemon or from what this unit reports ([UnitFacts.carBluetoothAddress]).
 */
object CarBluetoothRoute : OpenHeadunitFlags.ModuleRoute {

    @Volatile var context: Context? = null

    override fun localAddress(log: (String) -> Unit): String? {
        if (ZjSocketRoute.available()) return ZjSocketRoute.localAddress(log)
        if (ModuleCarPlayRoute.daemonReachable()) return ModuleCarPlayRoute.localAddress(log)
        val address = context?.let(UnitFacts::carBluetoothAddress)
        log("car's Bluetooth address for CarPlay: ${address ?: "unknown"}")
        return address
    }

    override fun connect(timeoutMillis: Long, isCancelled: () -> Boolean, log: (String) -> Unit): OpenHeadunitFlags.ModuleLink =
        if (ZjSocketRoute.available()) ZjSocketRoute.connect(maxOf(timeoutMillis, 45_000L), isCancelled, log)
        else if (ModuleCarPlayRoute.daemonReachable()) ModuleCarPlayRoute.connect(timeoutMillis, isCancelled, log)
        else IphoneCallIn.awaitCall(maxOf(timeoutMillis, 45_000L), isCancelled, log)
}
