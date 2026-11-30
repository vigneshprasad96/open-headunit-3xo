package com.andrerinas.openheadunit.carplay

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.os.SystemClock
import com.andrerinas.openheadunit.utils.AppLog
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * Bluetooth tests that cannot hang on this unit.
 *
 * Found in the car (2.1.3): the unit's Android Bluetooth is not a normal stack. A connect "succeeds"
 * in 27 ms, and a blocking read on that socket never returns, not even when the socket is closed from
 * another thread, so the head-unit check sat at "Testing the head unit's own Bluetooth" for minutes.
 * Here every test runs on its own thread with a hard limit ([bounded]), reads only what
 * `available()` says is there, and sends the iAP2 marker once a second as DiPlay does.
 *
 * Also found in the car: the iPhone lists the car's Bluetooth ("Mahindra") under Settings > General >
 * CarPlay > Other Cars, so the car's module announces CarPlay. When the driver taps it, the iPhone
 * calls in on CarPlay's channel ([IAP2_ACCESSORY]); [listenOptions] and [await] test whether that call
 * reaches an app on this unit.
 */
@SuppressLint("MissingPermission")
object CarBluetoothProbe {

    /** The iPhone's iAP2 service: the head unit calls the iPhone here. */
    val IAP2_IPHONE: UUID = UUID.fromString("00000000-deca-fade-deca-deafdecacafe")

    /** The car's iAP2 service: the iPhone calls the car here (Settings > General > CarPlay > the car). */
    val IAP2_ACCESSORY: UUID = UUID.fromString("00000000-deca-fade-deca-deafdecacaff")

    private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")

    private const val MARKER_EVERY_MS = 1_000L
    private const val POLL_MS = 50L

    /** What one conversation got. [stuck]: the Bluetooth stack never returned within the limit. */
    class Talk(
        val connected: Boolean,
        val connectMillis: Long,
        val markersSent: Int,
        val bytes: Long,
        val firstHex: String?,
        val echoMillis: Long?,
        val stuck: Boolean,
        val error: String?,
    ) {
        fun summary(): String = when {
            stuck -> "stuck (the Bluetooth stack did not return)"
            !connected -> "not connected (${error ?: "?"})"
            echoMillis != null -> "connected in $connectMillis ms, iPhone answered in $echoMillis ms"
            else -> "connected in $connectMillis ms, $markersSent markers sent, $bytes bytes back" +
                (firstHex?.let { " [$it]" } ?: "") + (error?.let { ", $it" } ?: "")
        }
    }

    private val STUCK = Talk(false, 0, 0, 0, null, null, true, null)

    /** Runs [block] on its own thread and gives up after [millis]; a stuck thread is left behind. */
    private fun <T : Any> bounded(millis: Long, name: String, block: () -> T): T? {
        val result = AtomicReference<T?>(null)
        val thread = Thread({ runCatching { result.set(block()) } }, name).apply { isDaemon = true; start() }
        thread.join(millis)
        return result.get()
    }

    /** The head unit calls the iPhone's iAP2 service and sends the marker each second for [waitMillis]. */
    fun dial(device: BluetoothDevice, waitMillis: Long): Talk = bounded(waitMillis + 15_000L, "carplay-probe-dial") {
        val socket = runCatching { device.createRfcommSocketToServiceRecord(IAP2_IPHONE) }
            .getOrElse { return@bounded Talk(false, 0, 0, 0, null, null, false, describe(it)) }
        val started = SystemClock.elapsedRealtime()
        try {
            socket.connect()
        } catch (e: Throwable) {
            runCatching { socket.close() }
            return@bounded Talk(false, SystemClock.elapsedRealtime() - started, 0, 0, null, null, false, describe(e))
        }
        converse(socket, SystemClock.elapsedRealtime() - started, waitMillis)
    } ?: STUCK

    /**
     * Talks on a connected [socket] (closing it afterwards): the iAP2 marker each second, and only reads
     * what is there, until the iPhone echoes the marker or [waitMillis] runs out.
     */
    fun converse(socket: BluetoothSocket, connectMillis: Long, waitMillis: Long): Talk {
        val scanner = Iap2Detect.Scanner()
        var sent = 0
        var echo: Long? = null
        var error: String? = null
        val start = SystemClock.elapsedRealtime()
        try {
            val input = socket.inputStream
            val output = socket.outputStream
            val buffer = ByteArray(256)
            var nextMarker = start
            while (echo == null && SystemClock.elapsedRealtime() - start < waitMillis) {
                val now = SystemClock.elapsedRealtime()
                if (now >= nextMarker) {
                    try {
                        output.write(Iap2Detect.MARKER)
                        runCatching { output.flush() }
                        sent++
                    } catch (e: Throwable) {
                        error = "write failed: ${describe(e)}"
                        break
                    }
                    nextMarker = now + MARKER_EVERY_MS
                }
                val ready = try { input.available() } catch (e: Throwable) { error = "read failed: ${describe(e)}"; break }
                if (ready > 0) {
                    val read = input.read(buffer, 0, minOf(ready, buffer.size))
                    if (read < 0) { error = "the link ended"; break }
                    scanner.feed(buffer, 0, read)
                    if (scanner.start() == Iap2Detect.Start.MARKER) echo = SystemClock.elapsedRealtime() - start
                } else {
                    Thread.sleep(POLL_MS)
                }
            }
        } catch (e: Throwable) {
            error = describe(e)
        } finally {
            runCatching { socket.close() }
        }
        return Talk(true, connectMillis, sent, scanner.total, scanner.firstHex(16), echo, false, error)
    }

    /** Which channels this unit lets an app listen on, label to null (works) or the error. */
    fun listenOptions(adapter: BluetoothAdapter): List<Pair<String, String?>> = listOf(
        "CarPlay (secure)" to { adapter.listenUsingRfcommWithServiceRecord("Wireless iAP", IAP2_ACCESSORY) },
        "CarPlay (insecure)" to { adapter.listenUsingInsecureRfcommWithServiceRecord("Wireless iAP", IAP2_ACCESSORY) },
        "serial port" to { adapter.listenUsingRfcommWithServiceRecord("Open Headunit", SPP) },
    ).map { (label, open) ->
        label to (bounded(5_000L, "carplay-probe-listen") {
            runCatching { open().close() }.exceptionOrNull()?.let(::describe) ?: "ok"
        } ?: "stuck").takeUnless { it == "ok" }
    }

    /** Opens a listener on CarPlay's channel, secure first; null when this unit allows neither. */
    fun listen(adapter: BluetoothAdapter): BluetoothServerSocket? =
        runCatching { adapter.listenUsingRfcommWithServiceRecord("Wireless iAP", IAP2_ACCESSORY) }.getOrNull()
            ?: runCatching { adapter.listenUsingInsecureRfcommWithServiceRecord("Wireless iAP", IAP2_ACCESSORY) }.getOrNull()

    /**
     * Waits up to [waitMillis] for the iPhone to call in on CarPlay's channel (the driver taps the car
     * in the iPhone's CarPlay settings), then talks iAP2 on it. Null when this unit lets no app listen.
     */
    fun await(adapter: BluetoothAdapter, waitMillis: Long): Talk? {
        val server = listen(adapter) ?: return null
        val accepted = bounded(waitMillis + 2_000L, "carplay-probe-accept") {
            runCatching { server.accept(waitMillis.toInt()) }
        }
        runCatching { server.close() }
        val socket = accepted?.getOrNull()
            ?: return Talk(false, 0, 0, 0, null, null, accepted == null,
                accepted?.exceptionOrNull()?.let { "the iPhone did not call in (${describe(it)})" } ?: "the iPhone did not call in")
        AppLog.i("CarPlay probe: the iPhone called in on CarPlay's channel")
        return bounded(20_000L, "carplay-probe-talk") { converse(socket, 0, 12_000L) } ?: STUCK
    }

    fun describe(e: Throwable): String = "${e.javaClass.simpleName}: ${e.message ?: ""}".trim()

    /** True when [e] is how this unit's stack ends an accept or read we gave up on. */
    fun isClosed(e: Throwable): Boolean = e is IOException
}
