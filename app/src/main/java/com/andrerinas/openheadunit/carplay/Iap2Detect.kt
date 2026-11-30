package com.andrerinas.openheadunit.carplay

import com.andrerinas.openheadunit.connection.wifi.MacAddressPolicy
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The pure logic behind wireless CarPlay's Bluetooth start, kept apart from sockets and Android so it
 * can be tested on the JVM: the iAP2 marker and how to find it in a byte stream that arrives in
 * pieces, the module's address in the form DiPlay needs, and what one look at the car's Bluetooth
 * module ([ModuleCarPlayRoute.probe]) means.
 *
 * iAP2 over Bluetooth starts with the car: it sends the six-byte marker `FF 55 02 00 EE 10` and the
 * iPhone answers with the same six bytes. DiPlay's link engine sends it at once and every second, and
 * gives up unless the first six bytes it receives are exactly that marker. So a marker echo is the one
 * thing that proves a Bluetooth link really reaches the iPhone: a link can "connect" and still carry
 * nothing (see `ExternalBtPolicy`).
 */
object Iap2Detect {

    /** The iAP2 detect marker. The iPhone answers it with the same bytes. */
    val MARKER: ByteArray = byteArrayOf(0xFF.toByte(), 0x55, 0x02, 0x00, 0xEE.toByte(), 0x10)

    /** How many of the first received bytes are kept for reports. */
    const val FIRST_BYTES = 32

    /** Whether [bytes] begins with the whole marker. */
    fun startsWithMarker(bytes: ByteArray, length: Int = bytes.size): Boolean {
        if (length < MARKER.size) return false
        for (i in MARKER.indices) if (bytes[i] != MARKER[i]) return false
        return true
    }

    /** How the first bytes of a reply compare with the marker. */
    enum class Start {
        /** Nothing received yet. */
        EMPTY,

        /** What arrived so far is the beginning of the marker; the rest may still come. */
        PREFIX,

        /** The reply begins with the whole marker. */
        MARKER,

        /** The reply begins with something else. */
        OTHER,
    }

    /**
     * Follows a received byte stream that arrives in pieces of any size, and finds the marker in it.
     *
     * It answers two questions. [start]: how the stream *began*, which is what DiPlay checks on a
     * Bluetooth socket. [markerAt]: where a marker is among the bytes still held, which lets the module
     * route skip anything that came before it. A caller that mirrors the held bytes in a buffer of its
     * own (the module route leaves the bytes queued for DiPlay) drops the same [junk] count from that
     * buffer whenever it calls [discard], so the two stay in step.
     *
     * Not thread-safe: one reader feeds and asks.
     */
    class Scanner {
        private var held = ByteArray(64)
        private var size = 0
        private val first = ByteArray(FIRST_BYTES)
        private var firstCount = 0

        /** Every byte fed so far, including discarded ones. */
        var total = 0L
            private set

        /** Bytes held now: fed and not discarded. */
        val heldCount: Int get() = size

        fun feed(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset) {
            if (length <= 0) return
            val keep = minOf(length, FIRST_BYTES - firstCount)
            if (keep > 0) {
                System.arraycopy(bytes, offset, first, firstCount, keep)
                firstCount += keep
            }
            if (size + length > held.size) held = held.copyOf(maxOf(held.size * 2, size + length))
            System.arraycopy(bytes, offset, held, size, length)
            size += length
            total += length
        }

        /** How the stream began (judged on the first bytes ever fed, discards or not). */
        fun start(): Start {
            if (firstCount == 0) return Start.EMPTY
            val compare = minOf(firstCount, MARKER.size)
            for (i in 0 until compare) if (first[i] != MARKER[i]) return Start.OTHER
            return if (firstCount >= MARKER.size) Start.MARKER else Start.PREFIX
        }

        /** Where the marker begins among the held bytes, or -1 if it is not (yet) there. */
        fun markerAt(): Int {
            var i = 0
            while (i + MARKER.size <= size) {
                if (matchesAt(i)) return i
                i++
            }
            return -1
        }

        /**
         * Held bytes at the front that are not part of a marker: everything before a marker that is
         * there, otherwise everything but the tail that could still become one.
         */
        fun junk(): Int {
            val at = markerAt()
            if (at >= 0) return at
            return size - longestMarkerPrefixAtEnd()
        }

        /** Forget the first [count] held bytes. */
        fun discard(count: Int) {
            val n = count.coerceIn(0, size)
            if (n == 0) return
            System.arraycopy(held, n, held, 0, size - n)
            size -= n
        }

        /** The first bytes received (up to [FIRST_BYTES]) as hex, or null if none came. */
        fun firstHex(limit: Int = FIRST_BYTES): String? =
            if (firstCount == 0) null else hex(first.copyOf(firstCount), limit)

        private fun matchesAt(index: Int): Boolean {
            for (j in MARKER.indices) if (held[index + j] != MARKER[j]) return false
            return true
        }

        /** The longest tail of the held bytes (shorter than the marker) that the marker starts with. */
        private fun longestMarkerPrefixAtEnd(): Int {
            var k = minOf(MARKER.size - 1, size)
            while (k > 0) {
                var match = true
                for (j in 0 until k) {
                    if (held[size - k + j] != MARKER[j]) { match = false; break }
                }
                if (match) return k
                k--
            }
            return 0
        }
    }

    /**
     * A Bluetooth address as DiPlay needs it (`AA:BB:CC:DD:EE:FF`), from the forms the module's
     * daemon and vendor properties use (`00025BD350BC`), or null when it is not a real address
     * (blank, malformed, all zeros, Android's `02:00:00:00:00:00` mask, or broadcast).
     */
    fun normalizeMac(raw: String?): String? =
        MacAddressPolicy.parse(raw, allowBare = true)?.takeUnless { it == "FF:FF:FF:FF:FF:FF" }

    /** Space-separated lower-case hex of at most [limit] bytes, with the full length noted when cut. */
    fun hex(bytes: ByteArray, limit: Int = FIRST_BYTES): String {
        val shown = if (bytes.size > limit) bytes.copyOf(limit) else bytes
        val text = shown.joinToString(" ") { String.format(Locale.US, "%02x", it) }
        return if (bytes.size > limit) "$text … (${bytes.size} bytes)" else text
    }
}

/** How far one attempt through the car's Bluetooth module got with the vendor daemon. */
enum class ModuleReach {
    /** Nothing listens on the daemon's port (connection refused). */
    REFUSED,

    /** The port could not be opened for another reason (timeout, permission). */
    UNREACHABLE,

    /** Connected, but the daemon never greeted us: it serves one client and another one holds it. */
    NO_GREETING,

    /** Connected, and the daemon closed the connection before it greeted us. */
    ENDED_EARLY,

    /** The daemon greeted us (InitInfo), so this app holds its client slot. */
    GREETED,
}

/** The phone the module reports (LinkInfo2), as far as it says. */
data class ModulePhone(val name: String?, val mac: String?, val type: Int?) {
    /** The phone's name, or its address, or null. */
    fun label(): String? = name?.takeIf { it.isNotBlank() } ?: mac?.takeIf { it.isNotBlank() }

    fun technical(): String = listOfNotNull(
        name?.takeIf { it.isNotBlank() }?.let { "\"$it\"" },
        mac?.takeIf { it.isNotBlank() },
        type?.let { "phone_type=$it" },
    ).joinToString(" ").ifEmpty { "unnamed" }
}

/** What one `enable_type` got from the module in one attempt. */
data class ModuleTypeResult(
    val enableType: Int,
    val reach: ModuleReach,
    /** A LinkInfo or LinkInfo2 said a phone is connected to the module. */
    val phoneConnected: Boolean = false,
    val phone: ModulePhone? = null,
    /** The iPhone answered the marker. */
    val echo: Boolean = false,
    /** Bytes that came before the marker reply (normally 0). */
    val bytesBeforeEcho: Int = 0,
    /** The first bytes the phone sent, as hex. */
    val firstBytes: String? = null,
    val bytesReceived: Long = 0,
    val markersSent: Int = 0,
    /** The last PhoneLinkState, if the daemon sent one (`is_linked=… link_type=…`). Never proof alone. */
    val linkState: String? = null,
    /** Why the daemon's connection ended during the attempt, if it did. */
    val ended: String? = null,
    /** The connect failure, for [ModuleReach.REFUSED] and [ModuleReach.UNREACHABLE]. */
    val detail: String? = null,
    /** Milliseconds from the first marker to the reply. */
    val echoMillis: Long? = null,
) {
    /** One technical line, for logs and the brackets of the check's text. */
    fun summary(): String = "mode $enableType: " + when (reach) {
        ModuleReach.REFUSED -> "refused" + (detail?.let { " ($it)" } ?: "")
        ModuleReach.UNREACHABLE -> "not reachable" + (detail?.let { " ($it)" } ?: "")
        ModuleReach.NO_GREETING -> "no InitInfo within ${ModuleCarPlayRoute.GREETING_WAIT_MS / 1000} s"
        ModuleReach.ENDED_EARLY -> "closed before InitInfo" + (ended?.let { " ($it)" } ?: "")
        ModuleReach.GREETED -> listOfNotNull(
            if (phoneConnected) "phone connected" + (phone?.let { " ${it.technical()}" } ?: "") else "no phone connected",
            "$markersSent marker${if (markersSent == 1) "" else "s"} sent",
            when {
                echo -> "CarPlay reply" + (echoMillis?.let { " after $it ms" } ?: "") +
                    (if (bytesBeforeEcho > 0) " after $bytesBeforeEcho other bytes" else "") +
                    (firstBytes?.let { " [$it]" } ?: "")
                firstBytes != null -> "reply not CarPlay [$firstBytes]"
                else -> "no reply"
            },
            linkState?.let { "PhoneLinkState $it" },
            ended?.let { "ended: $it" },
        ).joinToString(", ")
    }
}

/**
 * The answer of the head-unit check about the car's Bluetooth module, from [ModuleCarPlayRoute.probe].
 */
data class ModuleProbeOutcome(
    val kind: Kind,
    /** The `enable_type` the iPhone answered on ([Kind.CARPLAY_OK]). */
    val enableType: Int? = null,
    /** The reply's first bytes ([Kind.CARPLAY_OK]). */
    val firstBytes: String? = null,
    /** The phone the module reported, if any. */
    val phone: ModulePhone? = null,
    /** [Kind.BUSY]: this app's own wireless Android Auto holds the daemon. */
    val ownAndroidAuto: Boolean = false,
    /** [Kind.BUSY]: CarPlay itself is using the daemon (starting or running). */
    val ownCarPlay: Boolean = false,
    val tried: List<ModuleTypeResult> = emptyList(),
) {
    enum class Kind {
        /** Nothing listens on the daemon's port: this unit has no such service for apps. */
        NOT_LISTENING,

        /** The daemon did not serve us: another program holds its one client slot. */
        BUSY,

        /** The daemon served us, but never reported a connected phone, and nothing answered. */
        NO_PHONE,

        /** A phone is connected to the module, but no marker reply came back in any mode. */
        NO_CARPLAY,

        /** The iPhone answered the marker through the module: CarPlay can start this way. */
        CARPLAY_OK,
    }

    /** One technical line, for logs and reports. */
    fun technical(): String = buildString {
        append(kind.name)
        when {
            kind == Kind.CARPLAY_OK -> append(" mode $enableType reply [$firstBytes]")
            ownAndroidAuto -> append(" (this app's wireless Android Auto holds the daemon)")
            ownCarPlay -> append(" (CarPlay is using the daemon)")
        }
        phone?.let { append(", phone ${it.technical()}") }
        if (tried.isNotEmpty()) append("; ").append(tried.joinToString("; ") { it.summary() })
    }

    companion object {
        /**
         * What a run of attempts means, in this order: a marker reply anywhere is proof; a refused
         * first connection means no service; an attempt the daemon did not serve means busy; a phone
         * the module reported without a reply means the module does not carry CarPlay to it; else no
         * phone. A daemon's PhoneLinkState never decides it.
         */
        fun classify(
            tried: List<ModuleTypeResult>,
            ownAndroidAuto: Boolean = false,
            ownCarPlay: Boolean = false,
        ): ModuleProbeOutcome {
            val phone = tried.lastOrNull { it.phoneConnected && it.phone != null }?.phone
                ?: tried.lastOrNull { it.phone != null }?.phone
            if (ownAndroidAuto || ownCarPlay) {
                return ModuleProbeOutcome(Kind.BUSY, ownAndroidAuto = ownAndroidAuto, ownCarPlay = ownCarPlay, tried = tried)
            }
            tried.firstOrNull { it.echo }?.let {
                return ModuleProbeOutcome(Kind.CARPLAY_OK, it.enableType, it.firstBytes, it.phone ?: phone, tried = tried)
            }
            if (tried.isEmpty()) return ModuleProbeOutcome(Kind.BUSY, tried = tried)
            if (tried.first().reach == ModuleReach.REFUSED) return ModuleProbeOutcome(Kind.NOT_LISTENING, tried = tried)
            if (tried.any { it.reach != ModuleReach.GREETED && it.reach != ModuleReach.REFUSED }) {
                return ModuleProbeOutcome(Kind.BUSY, phone = phone, tried = tried)
            }
            if (tried.none { it.reach == ModuleReach.GREETED }) return ModuleProbeOutcome(Kind.NOT_LISTENING, tried = tried)
            return if (tried.any { it.phoneConnected }) ModuleProbeOutcome(Kind.NO_CARPLAY, phone = phone, tried = tried)
            else ModuleProbeOutcome(Kind.NO_PHONE, phone = phone, tried = tried)
        }
    }
}

/**
 * A bounded, timestamped log of what went over the module daemon's socket, for the CarPlay report:
 * the last [capacity] lines, oldest dropped first. Thread-safe.
 */
class ModuleJournal(
    private val capacity: Int = 150,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lines = ArrayDeque<String>()
    private val format = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    fun add(text: String) = synchronized(this) {
        while (lines.size >= capacity) lines.removeFirst()
        lines.addLast(format.format(Date(clock())) + " " + text)
    }

    /** Marks the start of a connect, a probe or an address read. */
    fun begin(title: String) = add("== $title ==")

    fun snapshot(): List<String> = synchronized(this) { lines.toList() }

    fun clear() = synchronized(this) { lines.clear() }
}
