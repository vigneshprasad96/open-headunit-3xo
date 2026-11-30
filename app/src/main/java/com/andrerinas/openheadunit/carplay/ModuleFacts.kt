package com.andrerinas.openheadunit.carplay

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.Context
import com.andrerinas.openheadunit.utils.SystemProperties
import java.io.File

/**
 * Quick, read-only facts about the car's own Bluetooth module, for the CarPlay report and the head-unit
 * check: which vendor Bluetooth programs and serial lines exist, what the vendor properties say,
 * whether anything listens on the module daemon's ports (and which app holds a connection to it),
 * which vendor link apps are installed, and how Android's own Bluetooth presents itself.
 *
 * Nothing here opens a connection or changes anything, and [collect] never throws. It reads files
 * and lists packages, so call it off the main thread.
 */
object ModuleFacts {

    /** Vendor Bluetooth daemons and the serial lines a separate Bluetooth module sits behind. */
    val FILES = listOf(
        "/system/bin/gocsdk",
        "/system/bin/gocsdk_zj",
        "/system/bin/gocsdk_lt",
        "/dev/ttyS3",
        "/dev/rf_serial",
        "/dev/zj_bt_serial",
        "/dev/goc_serial",
        "/dev/socket/goc_rfcom",
    )

    /** Vendor properties that name the Bluetooth set-up or the module's address. */
    val PROPERTIES = listOf(
        "rw.zlink.bt.type",
        "rw.zj.bt.type",
        "persist.zj.BTmac",
        "persist.zlink.carplay.mac",
        "bt.goc.type",
    )

    /** The module daemon's port (0x0C50), which carries the RFCOMM bytes the module route uses. */
    const val DAEMON_PORT = 3152

    /** The daemon's second port (0xE14D), the vendor's own `zj` protocol. Reported, never used. */
    const val ZJ_PORT = 57677

    private val PACKAGE_PREFIXES = listOf("net.easyconn", "com.zjinnova", "com.zlink", "com.tw.")
    private const val MAX_PACKAGES = 40

    /** One row of `/proc/net/tcp` or `/proc/net/tcp6`. */
    data class TcpRow(
        val proto: String,
        val localAddress: String,
        val localPort: Int,
        val remoteAddress: String,
        val remotePort: Int,
        val state: String,
        val uid: Int,
    ) {
        val listening: Boolean get() = state == "LISTEN"
    }

    class Facts(
        /** Each of [FILES] and whether it exists. */
        val files: Map<String, Boolean>,
        /** Each of [PROPERTIES] and its value ("" when unset). */
        val properties: Map<String, String>,
        /** Rows on the daemon's ports with the app holding each, or null when `/proc/net` cannot be read. */
        val sockets: List<Pair<TcpRow, String>>?,
        /** Why [sockets] is null or partial. */
        val socketsNote: String?,
        /** Installed vendor link and CarPlay apps, with their versions. */
        val packages: List<String>,
        /** Android's own Bluetooth: name, address, scan mode, state. */
        val androidBluetooth: String,
        /** Anything that went wrong while collecting. */
        val problems: List<String>,
    ) {
        /** Whether something listens on 3152 now; null when `/proc/net` cannot be read. */
        val daemonListening: Boolean?
            get() = sockets?.any { it.first.localPort == DAEMON_PORT && it.first.listening }

        /** The apps that hold a connection to the daemon now (the client end of it). */
        val daemonClients: List<String>
            get() = sockets.orEmpty()
                .filter { it.first.remotePort == DAEMON_PORT && it.first.state == "ESTABLISHED" }
                .map { it.second }
                .distinct()

        /** The vendor programs and serial lines found, by short name. */
        val found: List<String> get() = files.filterValues { it }.keys.map { it.substringAfterLast('/') }

        /**
         * One technical line for the brackets of the check's text. [listening] replaces what the socket
         * table says when a connection attempt has just answered the question.
         */
        fun summary(listening: Boolean? = daemonListening): String = listOfNotNull(
            when (listening) {
                true -> "port $DAEMON_PORT listening"
                false -> "nothing listens on 127.0.0.1:$DAEMON_PORT"
                null -> "port $DAEMON_PORT unknown (${socketsNote ?: "/proc/net unreadable"})"
            },
            daemonClients.takeIf { it.isNotEmpty() }?.let { "connected: ${it.joinToString()}" },
            found.takeIf { it.isNotEmpty() }?.let { "found: ${it.joinToString()}" },
            properties.filterValues { it.isNotBlank() }.takeIf { it.isNotEmpty() }
                ?.entries?.joinToString { "${it.key}=${it.value}" },
        ).joinToString("; ")

        /** The report's lines. */
        fun lines(): List<String> = buildList {
            add("files: " + files.entries.joinToString { "${it.key} ${if (it.value) "yes" else "no"}" })
            add("properties: " + properties.entries.joinToString { "${it.key}=\"${it.value}\"" })
            when {
                sockets == null -> add("sockets on $DAEMON_PORT/$ZJ_PORT: ${socketsNote ?: "unreadable"}")
                sockets.isEmpty() -> add("sockets on $DAEMON_PORT/$ZJ_PORT: none" + (socketsNote?.let { " ($it)" } ?: ""))
                else -> {
                    add("sockets on $DAEMON_PORT/$ZJ_PORT:" + (socketsNote?.let { " ($it)" } ?: ""))
                    sockets.forEach { (row, owner) ->
                        add("  ${row.proto} ${row.state} ${row.localAddress}:${row.localPort} -> " +
                            "${row.remoteAddress}:${row.remotePort} uid ${row.uid} ($owner)")
                    }
                }
            }
            add("vendor and CarPlay apps: " + packages.ifEmpty { listOf("none") }.joinToString())
            add("Android Bluetooth: $androidBluetooth")
            if (problems.isNotEmpty()) add("problems: " + problems.joinToString("; "))
        }
    }

    /** Collects the facts. Never throws. */
    fun collect(context: Context): Facts {
        val problems = ArrayList<String>()
        fun <T> guard(what: String, fallback: T, block: () -> T): T = try {
            block()
        } catch (t: Throwable) {
            problems += "$what: ${t.javaClass.simpleName}"
            fallback
        }

        val files = guard("files", emptyMap()) { fileFacts() }
        val properties = guard("properties", emptyMap()) {
            PROPERTIES.associateWith { key -> runCatching { SystemProperties.get(key, "") }.getOrNull()?.trim().orEmpty() }
        }
        val pm = runCatching { context.packageManager }.getOrNull()
        var socketsNote: String? = null
        val sockets: List<Pair<TcpRow, String>>? = guard("sockets", null) {
            val rows = ArrayList<TcpRow>()
            var readable = 0
            val notes = ArrayList<String>()
            for ((proto, path) in listOf("tcp" to "/proc/net/tcp", "tcp6" to "/proc/net/tcp6")) {
                try {
                    rows += parseTcp(proto, File(path).readLines(), setOf(DAEMON_PORT, ZJ_PORT))
                    readable++
                } catch (t: Throwable) {
                    notes += "$path unreadable (${t.javaClass.simpleName})"
                }
            }
            socketsNote = notes.takeIf { it.isNotEmpty() }?.joinToString("; ")
            if (readable == 0) null
            else rows.map { row -> row to owner(row.uid) { uid -> pm?.getNameForUid(uid) } }
        }
        val packages = guard("packages", emptyList()) {
            pm?.getInstalledPackages(0).orEmpty()
                .filter { info ->
                    val name = info.packageName
                    PACKAGE_PREFIXES.any { name.startsWith(it) } || name.contains("carplay", ignoreCase = true)
                }
                .map { "${it.packageName} ${it.versionName ?: ""}".trim() }
                .sorted()
                .take(MAX_PACKAGES)
        }
        val adapter = guard("Android Bluetooth", "unknown") { androidBluetooth(context) }
        return Facts(files, properties, sockets, socketsNote, packages, adapter, problems)
    }

    /** Whether each of [FILES] exists. SELinux can hide a node from `exists()`, so a listing of its folder counts too. */
    private fun fileFacts(): Map<String, Boolean> {
        val listings = HashMap<String, Set<String>>()
        return FILES.associateWith { path ->
            val file = File(path)
            runCatching { file.exists() }.getOrDefault(false) || run {
                val parent = file.parent ?: return@run false
                val names = listings.getOrPut(parent) {
                    runCatching { File(parent).list()?.toSet() }.getOrNull() ?: emptySet()
                }
                file.name in names
            }
        }
    }

    @SuppressLint("MissingPermission", "HardwareIds")
    private fun androidBluetooth(context: Context): String {
        val adapter = CarPlayWireless.adapter(context) ?: return "none"
        val name = runCatching { adapter.name }.getOrNull()
        val address = runCatching { adapter.address }.getOrNull()
        val scanMode = runCatching { adapter.scanMode }.getOrNull()
        val state = runCatching { adapter.state }.getOrNull()
        return "name \"${name ?: "?"}\", address ${address ?: "?"}, scan mode ${scanMode?.let(::scanModeName) ?: "?"}, " +
            "state ${state?.let(::stateName) ?: "?"}"
    }

    private fun scanModeName(mode: Int): String = when (mode) {
        BluetoothAdapter.SCAN_MODE_NONE -> "$mode (not visible)"
        BluetoothAdapter.SCAN_MODE_CONNECTABLE -> "$mode (connectable, not discoverable)"
        BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE -> "$mode (discoverable)"
        else -> "$mode"
    }

    private fun stateName(state: Int): String = when (state) {
        BluetoothAdapter.STATE_OFF -> "off"
        BluetoothAdapter.STATE_TURNING_ON -> "turning on"
        BluetoothAdapter.STATE_ON -> "on"
        BluetoothAdapter.STATE_TURNING_OFF -> "turning off"
        else -> "$state"
    }

    /** The app behind [uid], as the package manager names it, or "uid N". */
    internal fun owner(uid: Int, nameForUid: (Int) -> String?): String =
        runCatching { nameForUid(uid) }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: if (uid == 0) "root" else "uid $uid"

    /**
     * The rows of a `/proc/net/tcp`-style table whose local or remote port is in [ports]. Lines that do
     * not parse are skipped. Pure; [lines] is the whole file, header included.
     */
    internal fun parseTcp(proto: String, lines: List<String>, ports: Set<Int>): List<TcpRow> {
        val rows = ArrayList<TcpRow>()
        for (line in lines) {
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size < 8 || !parts[0].endsWith(":")) continue
            val local = splitEndpoint(parts[1]) ?: continue
            val remote = splitEndpoint(parts[2]) ?: continue
            if (local.second !in ports && remote.second !in ports) continue
            val uid = parts[7].toIntOrNull() ?: continue
            rows += TcpRow(proto, local.first, local.second, remote.first, remote.second, tcpState(parts[3]), uid)
        }
        return rows
    }

    /** `0100007F:0C50` as ("127.0.0.1", 3152). */
    private fun splitEndpoint(text: String): Pair<String, Int>? {
        val colon = text.lastIndexOf(':')
        if (colon <= 0) return null
        val port = text.substring(colon + 1).toIntOrNull(16) ?: return null
        return decodeAddress(text.substring(0, colon)) to port
    }

    /** The kernel's hex address: IPv4 in host (little-endian) byte order, IPv6 as four such words. */
    internal fun decodeAddress(hex: String): String {
        fun v4(word: String): String? {
            val value = word.toLongOrNull(16) ?: return null
            return (0 until 4).joinToString(".") { ((value shr (8 * it)) and 0xFF).toString() }
        }
        return when (hex.length) {
            8 -> v4(hex) ?: hex
            32 -> when {
                hex.all { it == '0' } -> "::"
                // IPv4-mapped (::ffff:a.b.c.d): the third word is 0000FFFF in kernel order.
                hex.substring(0, 16).all { it == '0' } && hex.substring(16, 24).equals("FFFF0000", ignoreCase = true) ->
                    v4(hex.substring(24))?.let { "::ffff:$it" } ?: hex
                else -> "[$hex]"
            }
            else -> hex
        }
    }

    /** The kernel's TCP state number as its name. */
    internal fun tcpState(hex: String): String = when (hex.uppercase()) {
        "01" -> "ESTABLISHED"
        "02" -> "SYN_SENT"
        "03" -> "SYN_RECV"
        "04" -> "FIN_WAIT1"
        "05" -> "FIN_WAIT2"
        "06" -> "TIME_WAIT"
        "07" -> "CLOSE"
        "08" -> "CLOSE_WAIT"
        "09" -> "LAST_ACK"
        "0A" -> "LISTEN"
        "0B" -> "CLOSING"
        else -> "state $hex"
    }
}
