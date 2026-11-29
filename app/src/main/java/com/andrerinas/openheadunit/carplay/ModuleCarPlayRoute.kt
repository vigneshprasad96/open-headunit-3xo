package com.andrerinas.openheadunit.carplay

import android.os.SystemClock
import com.andrerinas.openheadunit.connection.wifi.modes.nativeaa.zbt.ZbtByteChannel
import com.andrerinas.openheadunit.connection.wifi.modes.nativeaa.zbt.ZbtMessages
import com.andrerinas.openheadunit.utils.AppLog
import com.shilapi.xcertplay.OpenHeadunitFlags
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Wireless CarPlay's Bluetooth start through the head unit's own Bluetooth module (experimental).
 *
 * On this kind of unit the iPhone pairs with the module (the car's name and PIN in TopWay's
 * Bluetooth app), which apps cannot reach through `android.bluetooth`. Vendor CarPlay apps (ZLink)
 * reach it through the vendor daemon `gocsdk_zj` on 127.0.0.1:3152, and so does Open Headunit's
 * own wireless Android Auto route ([ZbtByteChannel]): message 0x105 carries the raw RFCOMM bytes
 * both ways. This route asks the daemon for a CarPlay link instead and hands those bytes to DiPlay,
 * which runs iAP2 over them exactly as over an Android RFCOMM socket. Everything after that (Wi-Fi,
 * AirPlay) is DiPlay's usual wireless path.
 *
 * What is known: `RequestInit.enable_type = 2` is Android Auto (confirmed on device); the daemon also
 * accepts 1, 3 and 8. In ZLink-type firmware 1 is understood to be CarPlay and 3 "whatever the
 * connected phone is". Neither is confirmed, so this tries [ENABLE_TYPES] in turn and logs every
 * control frame: the head-unit check ([probe]) shows which one, if any, links the iPhone.
 */
object ModuleCarPlayRoute : OpenHeadunitFlags.ModuleRoute {

    /** `enable_type` values tried for CarPlay, in order. */
    val ENABLE_TYPES = listOf(1, 3)

    private const val IDENTITY_WAIT_MS = 3_000L
    /** How often the module is asked again to link the phone while we wait. */
    private const val RECONNECT_EVERY_MS = 8_000L

    @Volatile private var cachedAddress: String? = null

    /** Whether anything listens on the daemon's port now (a quick connect, then closed). */
    fun daemonReachable(): Boolean = runCatching {
        java.net.Socket().use { it.connect(java.net.InetSocketAddress(ZbtByteChannel.HOST, ZbtByteChannel.PORT), 1_500) }
        true
    }.getOrDefault(false)

    override fun localAddress(log: (String) -> Unit): String? {
        cachedAddress?.let { return it }
        val channel = try {
            ZbtByteChannel.open(
                enableType = ENABLE_TYPES.first(),
                onControlFrame = { id, body -> log("rx 0x${Integer.toHexString(id)} ${ZbtMessages.describe(id, body)}") },
                bufferRfcommData = false,
            )
        } catch (e: Exception) {
            log("daemon not reachable: ${e.message}")
            return null
        }
        channel.use {
            runCatching { it.requestLinkInfo() }
            val deadline = SystemClock.elapsedRealtime() + IDENTITY_WAIT_MS
            while (it.moduleMac == null && SystemClock.elapsedRealtime() < deadline) {
                if (it.pumpOnce(deadline) == ZbtByteChannel.Pump.ENDED) break
            }
            cachedAddress = it.moduleMac
        }
        log("module address ${cachedAddress ?: "not given"}")
        return cachedAddress
    }

    override fun connect(timeoutMillis: Long, isCancelled: () -> Boolean, log: (String) -> Unit): OpenHeadunitFlags.ModuleLink {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        var lastProblem = "no answer"
        for ((index, type) in ENABLE_TYPES.withIndex()) {
            if (isCancelled()) throw IOException("Cancelled")
            val left = deadline - SystemClock.elapsedRealtime()
            if (left <= 0) break
            val typeDeadline = SystemClock.elapsedRealtime() + left / (ENABLE_TYPES.size - index)
            val watch = LinkWatch()
            val channel = try {
                ZbtByteChannel.open(
                    enableType = type,
                    onControlFrame = { id, body -> watch.onControl(id, body, log) },
                    onRfcommData = { watch.onData(it) },
                    bufferRfcommData = true,
                )
            } catch (e: Exception) {
                throw IOException("The car's Bluetooth module cannot be reached (daemon on ${ZbtByteChannel.HOST}:${ZbtByteChannel.PORT}): ${e.message}", e)
            }
            log("enable_type=$type: waiting for the iPhone")
            var lastAsk = 0L
            try {
                while (!watch.linked && SystemClock.elapsedRealtime() < typeDeadline && !isCancelled()) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastAsk >= RECONNECT_EVERY_MS) {
                        lastAsk = now
                        runCatching { channel.requestReconnect(type) }
                        runCatching { channel.requestLinkInfo() }
                    }
                    if (channel.pumpOnce(minOf(typeDeadline, now + 1_000L)) { !isCancelled() } == ZbtByteChannel.Pump.ENDED) {
                        lastProblem = "the daemon closed the channel (${channel.closeReason})"
                        break
                    }
                }
            } catch (e: Exception) {
                lastProblem = "${e.javaClass.simpleName}: ${e.message}"
            }
            if (watch.linked && !channel.isFinished) {
                AppLog.i("CarPlay module route: iPhone linked with enable_type=$type (${watch.why})")
                log("enable_type=$type linked: ${watch.why}")
                return object : OpenHeadunitFlags.ModuleLink {
                    override val input: InputStream = channel.input
                    override val output: OutputStream = channel.output
                    override fun close() = channel.close()
                }
            }
            runCatching { channel.close() }
            if (!watch.linked) lastProblem = "enable_type=$type: the iPhone was not linked (${watch.summary()})"
            log(lastProblem)
        }
        if (isCancelled()) throw IOException("Cancelled")
        throw IOException("The car's Bluetooth module did not link the iPhone for CarPlay: $lastProblem")
    }

    /** What one enable_type got from the module in a short watch, for the head-unit check. */
    class ProbeResult(val enableType: Int, val linked: Boolean, val iap2: Boolean, val firstBytes: String?, val frames: List<String>)

    /**
     * Asks the module for a CarPlay link with [enableType] and watches for [millis]: link state from
     * the daemon, and the first bytes the iPhone sends (iAP2 starts with FF 55 or FF 5A). Sends no
     * data itself. Blocking.
     */
    fun probe(enableType: Int, millis: Long): ProbeResult {
        val watch = LinkWatch()
        val frames = ArrayList<String>()
        val channel = try {
            ZbtByteChannel.open(
                enableType = enableType,
                onControlFrame = { id, body ->
                    watch.onControl(id, body) {}
                    if (frames.size < 12) frames += "0x${Integer.toHexString(id)} ${ZbtMessages.describe(id, body)}"
                },
                onRfcommData = { watch.onData(it) },
                bufferRfcommData = false,
            )
        } catch (e: Exception) {
            return ProbeResult(enableType, false, false, null, listOf("not reachable: ${e.message}"))
        }
        channel.use {
            val deadline = SystemClock.elapsedRealtime() + millis
            var lastAsk = 0L
            while (SystemClock.elapsedRealtime() < deadline && watch.firstBytes == null) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastAsk >= RECONNECT_EVERY_MS) {
                    lastAsk = now
                    runCatching { it.requestReconnect(enableType) }
                    runCatching { it.requestLinkInfo() }
                }
                if (it.pumpOnce(minOf(deadline, now + 1_000L)) == ZbtByteChannel.Pump.ENDED) break
            }
        }
        val bytes = watch.firstBytes
        val iap2 = bytes != null && bytes.size >= 2 && bytes[0] == 0xFF.toByte() && (bytes[1] == 0x55.toByte() || bytes[1] == 0x5A.toByte())
        return ProbeResult(enableType, watch.linked, iap2, bytes?.let { ZbtMessages.hex(it, 16) }, frames)
    }

    /** Link evidence from the daemon: a PhoneLinkState saying linked, or bytes from the phone. */
    private class LinkWatch {
        @Volatile var linked = false
        @Volatile var why = ""
        @Volatile var firstBytes: ByteArray? = null
        private val seen = ArrayList<String>()

        fun onControl(id: Int, body: ByteArray, log: (String) -> Unit) {
            val text = ZbtMessages.describe(id, body)
            log("rx 0x${Integer.toHexString(id)} $text")
            synchronized(seen) { if (seen.size < 8) seen += text }
            if (id == ZbtMessages.PHONE_LINK_STATE && ZbtMessages.parse(body)?.int(2) == 1) {
                linked = true
                why = text
            }
        }

        fun onData(bytes: ByteArray) {
            if (bytes.isEmpty()) return
            if (firstBytes == null) firstBytes = bytes.copyOf(minOf(bytes.size, 32))
            linked = true
            if (why.isEmpty()) why = "bytes from the phone"
        }

        fun summary(): String = synchronized(seen) { if (seen.isEmpty()) "no frames" else seen.joinToString("; ") }
    }
}
