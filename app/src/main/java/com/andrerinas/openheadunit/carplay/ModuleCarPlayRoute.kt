package com.andrerinas.openheadunit.carplay

import android.os.SystemClock
import com.andrerinas.openheadunit.connection.wifi.modes.nativeaa.zbt.ZbtByteChannel
import com.andrerinas.openheadunit.connection.wifi.modes.nativeaa.zbt.ZbtDaemonReachability
import com.andrerinas.openheadunit.connection.wifi.modes.nativeaa.zbt.ZbtMessages
import com.andrerinas.openheadunit.connection.wifi.modes.nativeaa.zbt.socketCloser
import com.andrerinas.openheadunit.utils.AppLog
import com.shilapi.xcertplay.OpenHeadunitFlags
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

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
 * **The car speaks first.** iAP2 over Bluetooth starts with the accessory sending the marker
 * `FF 55 02 00 EE 10` ([Iap2Detect.MARKER]); the iPhone answers with the same six bytes and says
 * nothing before that. So waiting for the phone to talk, or for a PhoneLinkState (which no daemon has
 * ever been seen to send), never links anything. Each attempt here:
 *
 *  1. connects and waits up to [GREETING_WAIT_MS] for the daemon's InitInfo, which it sends to the
 *     one client it serves. No InitInfo means another program holds the daemon: busy, and no other
 *     mode is tried. (A daemon that only greets on request gets RequestInit after [NUDGE_AFTER_MS].)
 *  2. sends RequestInit and RequestReconn for the mode once each: they act on the module, so as few
 *     as possible;
 *  3. sends the marker through 0x105 every [MARKER_EVERY_MS] while it watches. A marker coming back
 *     is the proof: [connect] hands the link to DiPlay with the reply still queued (DiPlay reads it as
 *     the answer to its own marker; its parser drops any further echoes), [probe] reports it.
 *
 * What is known: `enable_type = 2` is Android Auto (confirmed on device); the daemon also accepts 1,
 * 3 and 8, none of them confirmed for CarPlay, so [ENABLE_TYPES] are tried in turn, the one that
 * worked last first. Every frame both ways goes to a bounded journal ([journalLines]) for the
 * CarPlay report.
 *
 * Some units have no such daemon at all (the module behind `gocsdk` on a serial line read only by
 * `com.tw.bt`): then nothing listens on the port and this route fails at once, saying so.
 */
object ModuleCarPlayRoute : OpenHeadunitFlags.ModuleRoute {

    /** `enable_type` values tried for CarPlay, in order (the last one that worked goes first). */
    val ENABLE_TYPES = listOf(1, 3, 8)

    /** How long the daemon has to greet a new client (InitInfo) before it counts as busy. */
    const val GREETING_WAIT_MS = 3_000L

    /** Silence after connecting before RequestInit goes out anyway, for a daemon that greets only when asked. */
    private const val NUDGE_AFTER_MS = 1_500L

    /** The marker goes out again this often until the iPhone answers, as DiPlay does it. */
    const val MARKER_EVERY_MS = 1_000L

    /** How long the head-unit check watches each mode. */
    const val PROBE_MS_PER_TYPE = 8_000L

    /** A mode is not worth trying with less time than this. */
    private const val MIN_TYPE_MS = 4_000L

    /**
     * A refused connection comes back at once on the unit; the timeout only bounds a daemon whose
     * queue of waiting connections is full (and Windows, where tests run, takes a second to refuse).
     */
    private const val CONNECT_TIMEOUT_MS = 3_000

    /** The socket's read timeout while an attempt watches, so the pump comes back well within a marker period. */
    private const val POLL_MS = 250

    /** Frames journaled after the link went to CarPlay, so a long session does not push the start out of the journal. */
    private const val JOURNAL_AFTER_HANDOVER = 40

    /** Why [connect] failed. Read [lastFailure] to tell a lasting reason from a passing one. */
    enum class Failure {
        /** This app's wireless Android Auto holds the daemon (passing). */
        ANDROID_AUTO_HOLDS,

        /** Nothing listens on the daemon's port: this unit has no such service for apps (lasting). */
        NOT_LISTENING,

        /** The daemon did not serve us: another program holds it (may pass). */
        BUSY,

        /** The head-unit check is using the daemon (passing). */
        CHECK_RUNNING,

        /** The daemon served us, but the iPhone never answered the marker in any mode. */
        NO_CARPLAY,

        /** The CarPlay start was cancelled. */
        CANCELLED,
    }

    /** The IOException [connect] throws, with the reason in plain words and [failure] for code. */
    class ModuleRouteException(val failure: Failure, message: String) : IOException(message)

    /** Why the last [connect] failed, or null when it linked (or none ran yet). */
    @Volatile var lastFailure: Failure? = null
        private set

    /** The last answer of [probe], or null when the check has not looked at the module yet. */
    @Volatile var lastProbe: ModuleProbeOutcome? = null
        private set

    /** The module's address (AA:BB:CC:DD:EE:FF) once the daemon has given it. */
    @Volatile private var cachedAddress: String? = null

    /** The mode the iPhone last answered on; tried first next time. */
    @Volatile private var lastWorkingType: Int? = null

    private val connecting = AtomicBoolean(false)
    private val probing = AtomicBoolean(false)

    /** The daemon connection a CarPlay session runs over, while it is open. */
    @Volatile private var sessionChannel: ZbtByteChannel? = null

    private val journal = ModuleJournal()

    /** The journal of the last connects, probes and address reads, oldest first, for the CarPlay report. */
    fun journalLines(): List<String> = journal.snapshot()

    /** The module's address as last given by the daemon, without asking it. */
    fun knownAddress(): String? = cachedAddress

    /** Forgets everything learnt in this process; for tests. */
    internal fun resetForTest() {
        cachedAddress = null
        lastWorkingType = null
        lastFailure = null
        lastProbe = null
        sessionChannel?.close()
        sessionChannel = null
        connecting.set(false)
        probing.set(false)
        journal.clear()
    }

    /** Whether anything listens on the daemon's port now (a quick connect, then closed). */
    fun daemonReachable(): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress(ZbtByteChannel.HOST, ZbtByteChannel.PORT), CONNECT_TIMEOUT_MS) }
        true
    }.getOrDefault(false)

    private fun sessionHoldsDaemon(): Boolean = sessionChannel?.isFinished == false

    private fun orderedTypes(): List<Int> {
        val first = lastWorkingType ?: return ENABLE_TYPES
        return listOf(first) + ENABLE_TYPES.filter { it != first }
    }

    private fun now(): Long = SystemClock.elapsedRealtime()

    // ---------------------------------------------------------------------------------------------
    // The module's address
    // ---------------------------------------------------------------------------------------------

    /**
     * The module's own Bluetooth address, which the iPhone knows the car by, as `AA:BB:CC:DD:EE:FF`.
     * Read from the daemon's InitInfo greeting without sending anything (the daemon greets every
     * client it serves), then kept. Null when the daemon is not there or busy.
     */
    override fun localAddress(log: (String) -> Unit): String? = localAddressAt(ZbtByteChannel.HOST, ZbtByteChannel.PORT, log)

    internal fun localAddressAt(host: String, port: Int, log: (String) -> Unit): String? {
        cachedAddress?.let {
            log("module address $it")
            return it
        }
        if (ZbtDaemonReachability.carrierLive() || ZbtDaemonReachability.carrierWantsClient()) {
            log("module address unknown: wireless Android Auto is using the car's Bluetooth")
            return null
        }
        if (connecting.get() || probing.get() || sessionHoldsDaemon()) {
            log("module address unknown: the car's Bluetooth service is in use")
            return null
        }
        journal.begin("reading the module's address (greeting only, nothing sent)")
        val watch = Watch(enableType = 0)
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            socket.soTimeout = POLL_MS
        } catch (e: Exception) {
            closeQuietly(socket)
            val why = if (e is ConnectException) "nothing listens on $host:$port" else "${e.javaClass.simpleName}: ${e.message}"
            journal.add("address: $why")
            log("module address unknown: $why")
            return null
        }
        val channel = try {
            channel(socket, watch, keepBytes = false)
        } catch (e: Exception) {
            closeQuietly(socket)
            log("module address unknown: ${e.javaClass.simpleName}")
            return null
        }
        channel.use {
            val deadline = now() + GREETING_WAIT_MS
            while (!watch.greeted && now() < deadline) {
                if (it.pumpOnce(deadline) == ZbtByteChannel.Pump.ENDED) break
            }
        }
        val address = cachedAddress
        val note = when {
            address != null -> "module address $address"
            watch.greeted -> "the daemon greeted without a usable address (${watch.rawModuleMac ?: "none"})"
            else -> "no greeting within ${GREETING_WAIT_MS / 1000} s (busy?)"
        }
        journal.add("address: $note")
        log(note)
        return address
    }

    // ---------------------------------------------------------------------------------------------
    // Connecting for CarPlay
    // ---------------------------------------------------------------------------------------------

    override fun connect(timeoutMillis: Long, isCancelled: () -> Boolean, log: (String) -> Unit): OpenHeadunitFlags.ModuleLink =
        connectTo(ZbtByteChannel.HOST, ZbtByteChannel.PORT, timeoutMillis, isCancelled, log)

    internal fun connectTo(
        host: String,
        port: Int,
        timeoutMillis: Long,
        isCancelled: () -> Boolean,
        log: (String) -> Unit,
    ): OpenHeadunitFlags.ModuleLink {
        val order = orderedTypes()
        journal.begin("CarPlay start through the car's Bluetooth: modes ${order.joinToString()} within ${timeoutMillis / 1000} s")
        if (ZbtDaemonReachability.carrierLive() || ZbtDaemonReachability.carrierWantsClient()) {
            throw failure(Failure.ANDROID_AUTO_HOLDS, "Wireless Android Auto is using the car's Bluetooth", log)
        }
        if (probing.get()) {
            throw failure(Failure.CHECK_RUNNING, "The head unit check is using the car's Bluetooth; CarPlay tries again after it", log)
        }
        sessionChannel?.let { stale ->
            // DiPlay closes its link when a session ends; one still open here belongs to no session.
            journal.add("closing a leftover CarPlay link (${stale.closeReason ?: "still open"})")
            sessionChannel = null
            stale.close()
        }
        if (!connecting.compareAndSet(false, true)) {
            throw failure(Failure.BUSY, "Another CarPlay start is using the car's Bluetooth", log)
        }
        try {
            val deadline = now() + timeoutMillis
            val results = ArrayList<ModuleTypeResult>()
            for ((index, type) in order.withIndex()) {
                if (isCancelled()) throw failure(Failure.CANCELLED, "Cancelled", log)
                val left = deadline - now()
                if (left <= 0) break
                val typeDeadline = now() + left / (order.size - index)
                val attempt = attempt(host, port, type, typeDeadline, keepBytes = true, isCancelled)
                results += attempt.result
                log(attempt.result.summary())
                attempt.link?.let { link ->
                    lastFailure = null
                    return link
                }
                if (isCancelled()) throw failure(Failure.CANCELLED, "Cancelled", log)
                when (attempt.result.reach) {
                    ModuleReach.REFUSED -> throw failure(Failure.NOT_LISTENING,
                        "The car's Bluetooth cannot be used by apps on this head unit (nothing listens on $host:$port)", log)
                    ModuleReach.UNREACHABLE, ModuleReach.NO_GREETING, ModuleReach.ENDED_EARLY -> throw failure(Failure.BUSY,
                        "The car's Bluetooth service is busy (another app holds the car's Bluetooth service?) " +
                            "[${attempt.result.summary()}]", log)
                    ModuleReach.GREETED -> Unit
                }
            }
            if (isCancelled()) throw failure(Failure.CANCELLED, "Cancelled", log)
            throw failure(Failure.NO_CARPLAY,
                "The iPhone did not answer with CarPlay data through the car's Bluetooth " +
                    "[${results.joinToString("; ") { it.summary() }.ifEmpty { "no time left" }}]", log)
        } finally {
            connecting.set(false)
        }
    }

    private fun failure(kind: Failure, message: String, log: (String) -> Unit): ModuleRouteException {
        lastFailure = kind
        journal.add("failed: $message")
        log(message)
        AppLog.w("CarPlay module route: $message")
        return ModuleRouteException(kind, message)
    }

    // ---------------------------------------------------------------------------------------------
    // The head-unit check
    // ---------------------------------------------------------------------------------------------

    /**
     * Whether CarPlay can start through the car's module, for "Check this head unit": the same steps
     * as [connect] for each mode, watching (nothing is kept for DiPlay) for up to [millisPerType], all
     * before [deadline] (elapsed realtime). Sends RequestInit and RequestReconn once per mode tried and
     * the marker each second. Blocking, up to about half a minute; never throws.
     */
    fun probe(
        millisPerType: Long = PROBE_MS_PER_TYPE,
        deadline: Long = Long.MAX_VALUE,
        keepGoing: () -> Boolean = { true },
    ): ModuleProbeOutcome = probeAt(ZbtByteChannel.HOST, ZbtByteChannel.PORT, millisPerType, deadline, keepGoing)

    internal fun probeAt(
        host: String,
        port: Int,
        millisPerType: Long,
        deadline: Long,
        keepGoing: () -> Boolean,
    ): ModuleProbeOutcome {
        val order = orderedTypes()
        journal.begin("head unit check: modes ${order.joinToString()}, up to ${millisPerType / 1000} s each")
        val ownAndroidAuto = ZbtDaemonReachability.carrierLive() || ZbtDaemonReachability.carrierWantsClient()
        val ownCarPlay = connecting.get() || sessionHoldsDaemon()
        if (ownAndroidAuto || ownCarPlay) {
            return finishProbe(ModuleProbeOutcome.classify(emptyList(), ownAndroidAuto, ownCarPlay))
        }
        if (!probing.compareAndSet(false, true)) {
            // Another check holds the daemon (the dialog is modal, so this should not happen).
            return finishProbe(ModuleProbeOutcome.classify(emptyList()))
        }
        try {
            val results = ArrayList<ModuleTypeResult>()
            // A squeezed share of the deadline is not worth a mode; an explicitly short look still is.
            val floor = minOf(MIN_TYPE_MS, millisPerType)
            for ((index, type) in order.withIndex()) {
                if (!keepGoing()) break
                val share = (deadline - now()) / (order.size - index)
                val budget = minOf(millisPerType, share)
                if (results.isNotEmpty() && budget < floor) break
                val attempt = try {
                    attempt(host, port, type, now() + maxOf(budget, floor), keepBytes = false, isCancelled = { !keepGoing() })
                } catch (e: Exception) {
                    Attempt(ModuleTypeResult(type, ModuleReach.UNREACHABLE, detail = "${e.javaClass.simpleName}: ${e.message}"), null)
                }
                results += attempt.result
                AppLog.i("CarPlay module check: ${attempt.result.summary()}")
                if (attempt.result.echo || attempt.result.reach != ModuleReach.GREETED) break
            }
            return finishProbe(ModuleProbeOutcome.classify(results))
        } finally {
            probing.set(false)
        }
    }

    private fun finishProbe(outcome: ModuleProbeOutcome): ModuleProbeOutcome {
        if (outcome.kind == ModuleProbeOutcome.Kind.CARPLAY_OK) lastWorkingType = outcome.enableType
        lastProbe = outcome
        journal.add("check: ${outcome.technical()}")
        AppLog.i("CarPlay module check: ${outcome.technical()}")
        return outcome
    }

    // ---------------------------------------------------------------------------------------------
    // One attempt with one enable_type
    // ---------------------------------------------------------------------------------------------

    private class Attempt(val result: ModuleTypeResult, val link: OpenHeadunitFlags.ModuleLink?)

    /**
     * Connect, wait for the greeting, ask for [type] once, and send the marker each second until the
     * iPhone answers or [deadline] passes. With [keepBytes] the received bytes stay queued in the
     * channel and a reply hands the open link back; without, the bytes are only watched.
     */
    private fun attempt(
        host: String,
        port: Int,
        type: Int,
        deadline: Long,
        keepBytes: Boolean,
        isCancelled: () -> Boolean,
    ): Attempt {
        val watch = Watch(type)
        journal.add("mode $type: connecting to $host:$port")
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            socket.soTimeout = POLL_MS
        } catch (e: Exception) {
            closeQuietly(socket)
            val reach = if (e is ConnectException) ModuleReach.REFUSED else ModuleReach.UNREACHABLE
            journal.add("mode $type: ${reach.name.lowercase()} (${e.javaClass.simpleName}: ${e.message})")
            return Attempt(watch.result(reach, detail = "${e.javaClass.simpleName}: ${e.message}"), null)
        }
        val channel = try {
            channel(socket, watch, keepBytes)
        } catch (e: Exception) {
            closeQuietly(socket)
            return Attempt(watch.result(ModuleReach.UNREACHABLE, detail = "${e.javaClass.simpleName}: ${e.message}"), null)
        }
        val keepGoing = { !isCancelled() }
        var handedOver = false
        try {
            // 1. The greeting: the daemon greets the one client it serves.
            val connectedAt = now()
            val greetBy = minOf(deadline, connectedAt + GREETING_WAIT_MS)
            var initSent = false
            while (!watch.greeted && now() < greetBy && !isCancelled()) {
                if (!initSent && now() - connectedAt >= NUDGE_AFTER_MS) {
                    initSent = true
                    journal.add("TX 0x101 RequestInit id=${ZbtByteChannel.REQUEST_INIT_ID} enable_type=$type (no greeting yet)")
                    channel.sendRequestInit(type)
                }
                val until = if (initSent) greetBy else minOf(greetBy, connectedAt + NUDGE_AFTER_MS)
                if (channel.pumpOnce(until, keepGoing) == ZbtByteChannel.Pump.ENDED) break
            }
            if (!watch.greeted) {
                val reach = if (channel.isFinished && !isCancelled()) ModuleReach.ENDED_EARLY else ModuleReach.NO_GREETING
                journal.add("mode $type: ${if (reach == ModuleReach.ENDED_EARLY) "closed before greeting (${channel.closeReason})" else "no greeting (busy)"}")
                return Attempt(watch.result(reach, ended = channel.closeReason?.takeIf { channel.isFinished }), null)
            }

            // 2. Ask for this mode, once.
            if (!initSent) {
                journal.add("TX 0x101 RequestInit id=${ZbtByteChannel.REQUEST_INIT_ID} enable_type=$type")
                channel.sendRequestInit(type)
            }
            journal.add("TX 0x114 RequestReconn is_bt_enable=1 enable_type=$type")
            channel.requestReconnect(type)
            journal.add("TX 0x103 LinkInfoRequest")
            channel.requestLinkInfo()

            // 3. The car speaks first: the marker each second until the iPhone answers.
            var nextMarker = now()
            var firstMarkerAt = 0L
            while (now() < deadline && !isCancelled()) {
                if (now() >= nextMarker) {
                    channel.sendRfcomm(Iap2Detect.MARKER)
                    watch.markers++
                    if (firstMarkerAt == 0L) firstMarkerAt = now()
                    journal.add("TX 0x105 marker ${Iap2Detect.hex(Iap2Detect.MARKER)} (#${watch.markers})")
                    nextMarker = now() + MARKER_EVERY_MS
                }
                val pump = channel.pumpOnce(minOf(deadline, nextMarker), keepGoing)
                val at = watch.scanner.markerAt()
                if (at >= 0) {
                    watch.echoMillis = now() - firstMarkerAt
                    watch.bytesBeforeEcho = (watch.scanner.total - watch.scanner.heldCount + at).toInt()
                    if (keepBytes) {
                        // DiPlay must read the marker first: anything before it goes.
                        drain(channel, at)
                        val link = handOver(channel, socket, type, watch)
                        handedOver = true
                        return Attempt(watch.result(ModuleReach.GREETED, echo = true), link)
                    }
                    journal.add("mode $type: the iPhone answered with CarPlay data")
                    return Attempt(watch.result(ModuleReach.GREETED, echo = true), null)
                }
                val junk = watch.scanner.junk()
                if (junk > 0) {
                    if (keepBytes) drain(channel, junk)
                    watch.scanner.discard(junk)
                }
                if (pump == ZbtByteChannel.Pump.ENDED) break
            }
            val ended = channel.closeReason?.takeIf { channel.isFinished && !isCancelled() }
            journal.add("mode $type: no CarPlay reply" + (ended?.let { " ($it)" } ?: ""))
            return Attempt(watch.result(ModuleReach.GREETED, ended = ended), null)
        } catch (e: Exception) {
            // A write failed (the daemon went away under us), or the socket refused an option.
            val why = "${e.javaClass.simpleName}: ${e.message}"
            journal.add("mode $type: $why")
            return Attempt(watch.result(if (watch.greeted) ModuleReach.GREETED else ModuleReach.ENDED_EARLY, ended = why), null)
        } finally {
            if (!handedOver) channel.close()
        }
    }

    /** A daemon channel on [socket] that sends nothing by itself (no RequestInit) and reports to [watch]. */
    private fun channel(socket: Socket, watch: Watch, keepBytes: Boolean): ZbtByteChannel =
        ZbtByteChannel(
            source = socket.getInputStream(),
            sink = socket.getOutputStream(),
            onControlFrame = watch::onControl,
            onRfcommData = watch::onData,
            onClose = socketCloser(socket),
            bufferRfcommData = keepBytes,
        )

    /** Reads and drops [count] queued bytes; only what is already queued, so it never blocks. */
    private fun drain(channel: ZbtByteChannel, count: Int) {
        var left = count
        if (left <= 0) return
        val buffer = ByteArray(minOf(left, 4096))
        while (left > 0 && channel.input.available() > 0) {
            val read = channel.input.read(buffer, 0, minOf(left, buffer.size))
            if (read <= 0) break
            left -= read
        }
    }

    /** The open link for DiPlay, with the iPhone's marker reply still queued at its front. */
    private fun handOver(channel: ZbtByteChannel, socket: Socket, type: Int, watch: Watch): OpenHeadunitFlags.ModuleLink {
        // DiPlay's reader blocks in the pump from here on; it needs no quick returns.
        runCatching { socket.soTimeout = ZbtByteChannel.READ_TIMEOUT_MS }
        lastWorkingType = type
        sessionChannel = channel
        watch.handedOver = true
        val what = "mode $type: the iPhone answered with CarPlay data after ${watch.echoMillis} ms " +
            "(${watch.markers} marker${if (watch.markers == 1) "" else "s"}); the link goes to CarPlay"
        journal.add(what)
        AppLog.i("CarPlay module route: $what")
        val output = JournalingOutput(channel.output, watch)
        return object : OpenHeadunitFlags.ModuleLink {
            override val input: InputStream = channel.input
            override val output: OutputStream = output
            override fun close() {
                journal.add("CarPlay link through the car's Bluetooth closed (${channel.closeReason ?: "by CarPlay"})")
                if (sessionChannel === channel) sessionChannel = null
                channel.close()
            }
        }
    }

    private fun closeQuietly(socket: Socket) {
        try { socket.close() } catch (_: Exception) { /* best effort */ }
    }

    /**
     * What one attempt sees on the daemon's socket, as it happens: the greeting, the phone the module
     * reports, PhoneLinkState (recorded, never taken as a link), and the bytes from the phone. Every
     * frame goes to the journal, and only a few once the link belongs to CarPlay.
     */
    private class Watch(private val enableType: Int) {
        @Volatile var greeted = false
        @Volatile var rawModuleMac: String? = null
        @Volatile var phoneConnected = false
        @Volatile var phone: ModulePhone? = null
        @Volatile var linkState: String? = null
        @Volatile var handedOver = false
        @Volatile var markers = 0
        @Volatile var echoMillis: Long? = null
        @Volatile var bytesBeforeEcho = 0
        val scanner = Iap2Detect.Scanner()
        private var journaledAfterHandover = 0

        fun onControl(id: Int, body: ByteArray) {
            val record = ZbtMessages.parse(body)
            when (id) {
                ZbtMessages.INIT_INFO -> {
                    greeted = true
                    rawModuleMac = record?.string(4)
                    Iap2Detect.normalizeMac(rawModuleMac)?.let { cachedAddress = it }
                }
                ZbtMessages.LINK_INFO -> record?.let {
                    if (it.int(3) == 1) phoneConnected = true
                    if (phone == null) phone = ModulePhone(null, null, it.int(2))
                }
                ZbtMessages.LINK_INFO2 -> record?.let {
                    if (it.int(3) == 1) phoneConnected = true
                    phone = ModulePhone(
                        name = it.string(8)?.takeIf { s -> s.isNotBlank() },
                        mac = it.string(7)?.takeIf { s -> s.isNotBlank() },
                        type = it.int(2),
                    )
                }
                ZbtMessages.PHONE_LINK_STATE -> record?.let { linkState = "is_linked=${it.int(2)} link_type=${it.int(3)}" }
            }
            note("RX 0x${Integer.toHexString(id)} ${ZbtMessages.describe(id, body)}")
        }

        fun onData(bytes: ByteArray) {
            if (!handedOver) scanner.feed(bytes)
            note("RX 0x105 ${bytes.size} bytes: ${Iap2Detect.hex(bytes)}")
        }

        fun onSent(bytes: Int, head: String) = note("TX 0x105 $bytes bytes: $head")

        /** CarPlay's reader and writer threads both report here once the link is theirs. */
        @Synchronized
        private fun note(line: String) {
            if (handedOver) {
                if (journaledAfterHandover >= JOURNAL_AFTER_HANDOVER) return
                if (++journaledAfterHandover == JOURNAL_AFTER_HANDOVER) {
                    journal.add("$line (journal stops here for this CarPlay session)")
                    return
                }
            }
            journal.add(if (enableType > 0 && !handedOver) "mode $enableType $line" else line)
        }

        fun result(
            reach: ModuleReach,
            echo: Boolean = false,
            ended: String? = null,
            detail: String? = null,
        ) = ModuleTypeResult(
            enableType = enableType,
            reach = reach,
            phoneConnected = phoneConnected,
            phone = phone,
            echo = echo,
            bytesBeforeEcho = if (echo) bytesBeforeEcho else 0,
            firstBytes = scanner.firstHex(),
            bytesReceived = scanner.total,
            markersSent = markers,
            linkState = linkState,
            ended = ended,
            detail = detail,
            echoMillis = if (echo) echoMillis else null,
        )
    }

    /** DiPlay's writes to the module link, journaled (the first bytes of each) while the journal allows. */
    private class JournalingOutput(private val target: OutputStream, private val watch: Watch) : OutputStream() {
        private val head = ByteArray(Iap2Detect.FIRST_BYTES)
        private var headCount = 0
        private var count = 0

        override fun write(b: Int) {
            target.write(b)
            note(byteArrayOf(b.toByte()), 0, 1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            target.write(b, off, len)
            note(b, off, len)
        }

        override fun flush() {
            target.flush()
            if (count > 0) {
                watch.onSent(count, Iap2Detect.hex(head.copyOf(headCount)) + if (count > headCount) " …" else "")
                count = 0
                headCount = 0
            }
        }

        override fun close() = target.close()

        private fun note(b: ByteArray, off: Int, len: Int) {
            val take = minOf(len, head.size - headCount)
            if (take > 0) {
                System.arraycopy(b, off, head, headCount, take)
                headCount += take
            }
            count += len
        }
    }
}
