package com.andrerinas.openheadunit.carplay

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.SystemClock
import com.andrerinas.openheadunit.utils.AppLog
import com.shilapi.xcertplay.OpenHeadunitFlags
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.SequenceInputStream

/**
 * Wireless CarPlay's Bluetooth start through `gocsdk`'s Zlink socket (2.4.1).
 *
 * Found on the 3XO's TopWay unit (reverse-engineered from /system/bin/gocsdk, see the handoff's
 * re/NOTES.md): with `persist.sys.tw.link` = 2 ("Zlink5") the daemon that owns the car's Bluetooth
 * module serves a Zlink CarPlay app on two channels, both open to every app:
 *  - `/dev/socket/zj_bt_socket`: the iPhone's iAP2 bytes, raw, both ways (no framing);
 *  - `/dev/zj_bt_serial`: a text line where it announces the module (`DB<address>`) and the iPhone's
 *    CarPlay channel coming up (`IS<flags><address>IE`).
 * Zlink is not installed, so the iPhone's CarPlay channel opens and nobody speaks. Confirmed in the
 * car: the iAP2 marker written to the socket comes straight back from the iPhone; other bytes do not.
 *
 * The car speaks first, as on every Bluetooth route: the marker goes out every second until the
 * iPhone answers, and DiPlay gets the link with that answer still queued at its front.
 */
object ZjSocketRoute : OpenHeadunitFlags.ModuleRoute {

    const val SOCKET = "/dev/socket/zj_bt_socket"
    const val CONTROL = "/dev/zj_bt_serial"
    private const val PREFS = "carplay_zj_route"
    private const val KEY_ADDRESS = "module_address"
    private const val MARKER_EVERY_MS = 1_000L
    private const val POLL_MS = 50

    @Volatile var context: Context? = null

    /** Whether this unit has the Zlink socket. */
    fun available(): Boolean = File(SOCKET).exists()

    override fun localAddress(log: (String) -> Unit): String? {
        val heard = readControlAddress(600)
        val prefs = context?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (heard != null) {
            prefs?.edit()?.putString(KEY_ADDRESS, heard)?.apply()
            log("car module address from gocsdk: $heard")
            return heard
        }
        val saved = prefs?.getString(KEY_ADDRESS, null)
        log("car module address: ${saved ?: "unknown"} (saved; gocsdk said nothing new)")
        return saved
    }

    /** Drains what gocsdk has queued on the control line (read only) and returns the module address it names. */
    fun readControlAddress(millis: Long): String? {
        val text = StringBuilder()
        CarModuleLine.watch(CONTROL, millis) { line ->
            // "+<ms> <n> bytes: 44 42 ..." back to text
            val hex = line.substringAfter("bytes: ", "").substringBefore("  <-")
            hex.split(' ').filter { it.length == 2 }.forEach { text.append(it.toInt(16).toChar()) }
        }
        return parseAddress(text.toString())
    }

    /** The module's address from gocsdk's `DB<12 hex>` or `IS<2 flags><12 hex>IE`, canonical; null if neither. */
    fun parseAddress(text: String): String? {
        val lines = text.split('\r', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        for (line in lines.asReversed()) {
            val raw = when {
                line.startsWith("DB") && line.length >= 14 -> line.substring(2, 14)
                line.startsWith("IS") && line.endsWith("IE") && line.length >= 18 -> line.substring(4, 16)
                else -> null
            }
            OpenHeadunitFlags.canonicalBluetoothAddress(raw)?.let { return it }
        }
        return null
    }

    override fun connect(timeoutMillis: Long, isCancelled: () -> Boolean, log: (String) -> Unit): OpenHeadunitFlags.ModuleLink {
        val socket = LocalSocket()
        try {
            socket.connect(LocalSocketAddress(SOCKET, LocalSocketAddress.Namespace.FILESYSTEM))
        } catch (e: IOException) {
            runCatching { socket.close() }
            throw IOException("cannot reach gocsdk's Zlink socket: ${e.message}", e)
        }
        log("connected to $SOCKET; sending the iAP2 marker until the iPhone answers")
        try {
            val input = socket.inputStream
            val output = socket.outputStream
            val deadline = SystemClock.elapsedRealtime() + timeoutMillis
            val received = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(512)
            var nextMarker = 0L
            var sent = 0
            while (true) {
                if (isCancelled()) throw IOException("Cancelled")
                val now = SystemClock.elapsedRealtime()
                if (now >= deadline) {
                    throw IOException("the iPhone did not answer on the Zlink socket within ${timeoutMillis / 1000} s " +
                        "($sent markers sent). On the iPhone: Settings > General > CarPlay, tap the car.")
                }
                if (now >= nextMarker) {
                    output.write(Iap2Detect.MARKER)
                    output.flush()
                    sent++
                    nextMarker = now + MARKER_EVERY_MS
                }
                // No read timeout here: on a LocalSocket an SO_RCVTIMEO expiry surfaces as
                // IOException("Try again") (EAGAIN), not SocketTimeoutException (2.4.1 died on it the
                // first time the iPhone took longer than 250 ms to answer). Read only what is already queued.
                val queuedNow = input.available()
                if (queuedNow == 0) {
                    SystemClock.sleep(POLL_MS.toLong())
                    continue
                }
                val n = input.read(buffer, 0, minOf(buffer.size, queuedNow))
                if (n < 0) throw IOException("gocsdk closed the Zlink socket")
                if (n > 0) {
                    received.write(buffer, 0, n)
                    val bytes = received.toByteArray()
                    val at = indexOf(bytes, Iap2Detect.MARKER)
                    if (at >= 0) {
                        log("the iPhone answered the marker after $sent sent; handing the link to CarPlay")
                        // DiPlay reads the iPhone's answer as the reply to its own marker.
                        val queued = bytes.copyOfRange(at, bytes.size)
                        return link(socket, SequenceInputStream(ByteArrayInputStream(queued), input), output)
                    }
                    if (received.size() > 4096) received.reset()
                }
            }
        } catch (e: Throwable) {
            runCatching { socket.close() }
            throw e
        }
    }

    private fun link(socket: LocalSocket, input: InputStream, output: OutputStream) = object : OpenHeadunitFlags.ModuleLink {
        override val input: InputStream = input
        override val output: OutputStream = output
        override fun close() {
            runCatching { socket.shutdownInput() }
            runCatching { socket.shutdownOutput() }
            runCatching { socket.close() }
            AppLog.i("CarPlay Zlink route: link closed")
        }
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}
