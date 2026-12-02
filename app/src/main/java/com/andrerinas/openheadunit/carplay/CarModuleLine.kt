package com.andrerinas.openheadunit.carplay

import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileDescriptor

/**
 * The car's Bluetooth module and the line it may hand CarPlay's data to apps on, for "Check this head
 * unit" (2.3.1).
 *
 * On the 3XO's unit the module (a GOC module driven by gocsdk) sits on the UART /dev/ttyS3 with a
 * /dev/zj_bt_serial beside it, and nothing listens on 127.0.0.1:3152, the ZJ bridge DiPlay's module
 * route talks to (2.3.0's check). The iPhone lists the module under CarPlay > Other Cars, so the module
 * announces CarPlay. If this app can open the data line itself, the iPhone's iAP2 handshake may arrive
 * on it when the driver taps the car on the iPhone. Only read here: nothing is written to the module,
 * which also carries the car's calls and music.
 */
object CarModuleLine {

    private val NODES = listOf("/dev/zj_bt_serial", "/dev/ttyS3")

    /** Names worth reporting: the ZJ bridge, the GOC module, CarPlay and its iAP2 transport. */
    private val INTEREST = Regex("zj|goc|carplay|iap|zlink|carlink|autokit|easyconn|3152|bt_serial", RegexOption.IGNORE_CASE)

    class Node(val path: String, val stat: String, val open: String, val fd: FileDescriptor?) {
        fun summary() = "${path.removePrefix("/dev/")}: $stat; open: $open"
        fun close() {
            fd?.let { runCatching { Os.close(it) } }
        }
    }

    /** Each line: its mode and owner, and whether this app can open it (read only, non-blocking). */
    fun probe(): List<Node> = NODES.map { path ->
        val stat = try {
            Os.stat(path).let { "${modeString(it.st_mode)} ${owner(it.st_uid)}:${owner(it.st_gid)}" }
        } catch (e: ErrnoException) {
            errno(e)
        } catch (e: Throwable) {
            e.javaClass.simpleName
        }
        var fd: FileDescriptor? = null
        val open = try {
            fd = Os.open(path, OsConstants.O_RDONLY or OsConstants.O_NONBLOCK or OsConstants.O_NOCTTY, 0)
            "yes (read only)"
        } catch (e: ErrnoException) {
            errno(e)
        } catch (e: Throwable) {
            e.javaClass.simpleName
        }
        Node(path, stat, open, fd)
    }

    class Heard(val bytes: Int, val head: String, val iap2: Boolean, val error: String?) {
        fun summary(): String = when {
            bytes == 0 && error != null -> "nothing read ($error)"
            bytes == 0 -> "nothing arrived"
            else -> "$bytes bytes, first: $head" + (if (iap2) " (CarPlay's iAP2 handshake)" else "") +
                (error?.let { "; then $it" } ?: "")
        }
    }

    /** Reads [fd] for [millis] and never longer, keeping the first 64 bytes. */
    fun listen(fd: FileDescriptor, millis: Long): Heard {
        val end = SystemClock.elapsedRealtime() + millis
        val buffer = ByteArray(512)
        val kept = ByteArrayOutputStream()
        var total = 0
        var error: String? = null
        val poll = StructPollfd().apply {
            this.fd = fd
            events = OsConstants.POLLIN.toShort()
        }
        while (true) {
            val left = end - SystemClock.elapsedRealtime()
            if (left <= 0) break
            try {
                if (Os.poll(arrayOf(poll), minOf(left, 500L).toInt()) <= 0) continue
                val revents = poll.revents.toInt()
                if (revents and (OsConstants.POLLERR or OsConstants.POLLHUP or OsConstants.POLLNVAL) != 0 &&
                    revents and OsConstants.POLLIN == 0) {
                    error = "the line hung up"
                    break
                }
                val n = Os.read(fd, buffer, 0, buffer.size)
                if (n > 0) {
                    total += n
                    if (kept.size() < 64) kept.write(buffer, 0, minOf(n, 64 - kept.size()))
                } else {
                    SystemClock.sleep(50) // end of data for now: do not spin
                }
            } catch (e: ErrnoException) {
                if (e.errno == OsConstants.EAGAIN || e.errno == OsConstants.EINTR) continue
                error = errno(e)
                break
            }
        }
        val head = kept.toByteArray()
        return Heard(total, head.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }, looksLikeIap2(head), error)
    }

    /**
     * For the laptop console: opens [path] read only (non-blocking, never as the controlling terminal)
     * and reports every chunk that arrives for [millis] as one line, "+<ms> <n> bytes: <hex>", marked
     * when it looks like iAP2. Never writes and never changes the line's settings. Returns a last line
     * with the totals or the reason it could not open or stopped.
     */
    fun watch(path: String, millis: Long, emit: (String) -> Unit): String {
        val fd = try {
            Os.open(path, OsConstants.O_RDONLY or OsConstants.O_NONBLOCK or OsConstants.O_NOCTTY, 0)
        } catch (e: ErrnoException) {
            return "cannot open $path: ${errno(e)}"
        }
        val start = SystemClock.elapsedRealtime()
        val end = start + millis
        val buffer = ByteArray(1024)
        var total = 0
        var chunks = 0
        var iap2 = false
        val poll = StructPollfd().apply {
            this.fd = fd
            events = OsConstants.POLLIN.toShort()
        }
        try {
            while (true) {
                val left = end - SystemClock.elapsedRealtime()
                if (left <= 0) break
                try {
                    if (Os.poll(arrayOf(poll), minOf(left, 500L).toInt()) <= 0) continue
                    val revents = poll.revents.toInt()
                    if (revents and (OsConstants.POLLERR or OsConstants.POLLHUP or OsConstants.POLLNVAL) != 0 &&
                        revents and OsConstants.POLLIN == 0) {
                        return "the line hung up after $total bytes in $chunks chunks"
                    }
                    val n = Os.read(fd, buffer, 0, buffer.size)
                    if (n <= 0) {
                        SystemClock.sleep(50)
                        continue
                    }
                    total += n
                    chunks++
                    val bytes = buffer.copyOf(n)
                    val marked = looksLikeIap2(bytes)
                    iap2 = iap2 || marked
                    emit("+${SystemClock.elapsedRealtime() - start} $n bytes: " +
                        bytes.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) } + if (marked) "  <- iAP2" else "")
                } catch (e: ErrnoException) {
                    if (e.errno == OsConstants.EAGAIN || e.errno == OsConstants.EINTR) continue
                    return "stopped after $total bytes: ${errno(e)}"
                }
            }
        } finally {
            runCatching { Os.close(fd) }
        }
        return "done: $total bytes in $chunks chunks over ${millis / 1000} s" + if (iap2) ", iAP2 seen" else ", no iAP2"
    }

    /** The iAP2 detect sequence (FF 55 02 00 EE 10) or the start of an iAP2 link packet (FF 5A). */
    private fun looksLikeIap2(bytes: ByteArray): Boolean {
        for (i in 0 until bytes.size - 1) {
            if (bytes[i] != 0xFF.toByte()) continue
            if (bytes[i + 1] == 0x5A.toByte()) return true
            if (bytes[i + 1] == 0x55.toByte() && i + 5 < bytes.size && bytes[i + 4] == 0xEE.toByte() && bytes[i + 5] == 0x10.toByte()) return true
        }
        return false
    }

    /**
     * What else on the unit names the module, its bridge or CarPlay: device nodes, programs, start-up
     * scripts, system apps (with their services, "+" exported) and system settings. The map for the
     * next way to reach the module, whatever the line itself allows.
     */
    fun software(context: Context): String {
        val parts = mutableListOf<String>()
        val dev = runCatching { File("/dev").list()?.filter { INTEREST.containsMatchIn(it) || it.startsWith("ttyS") }?.sorted() }
            .getOrNull().orEmpty()
        parts += "dev: " + dev.take(16).joinToString(", ").ifEmpty { "-" }

        val programs = listOf("/system/bin", "/system/xbin", "/vendor/bin", "/odm/bin").flatMap { dir ->
            runCatching { File(dir).list()?.filter { INTEREST.containsMatchIn(it) }?.map { "$dir/$it" } }.getOrNull().orEmpty()
        }
        parts += "programs: " + programs.take(12).joinToString(", ").ifEmpty { "-" }

        val scripts = (listOf("/system/etc/init", "/vendor/etc/init", "/odm/etc/init").flatMap { dir ->
            runCatching { File(dir).listFiles()?.toList() }.getOrNull().orEmpty()
        } + runCatching { File("/").listFiles()?.toList() }.getOrNull().orEmpty())
            .filter { it.name.endsWith(".rc") }
        val startUp = scripts.flatMap { file ->
            runCatching {
                file.readLines().map { it.trim() }.filter { it.isNotEmpty() && INTEREST.containsMatchIn(it) }
                    .map { "${file.name}: ${it.take(110)}" }
            }.getOrNull().orEmpty()
        }
        parts += "start-up: " + startUp.take(10).joinToString("\n  ").ifEmpty { "-" }

        val apps = runCatching { context.packageManager.getInstalledPackages(PackageManager.GET_SERVICES) }.getOrNull().orEmpty()
            .filter { INTEREST.containsMatchIn(it.packageName) || it.packageName.contains("bluetooth") || it.packageName == "com.tw.bt" }
            .map { p ->
                val services = p.services.orEmpty().joinToString(", ") { s -> s.name.substringAfterLast('.') + if (s.exported) "+" else "" }
                p.packageName + (p.versionName?.let { " $it" } ?: "") + if (services.isNotEmpty()) " [$services]" else ""
            }
        parts += "apps: " + apps.take(8).joinToString("; ").ifEmpty { "-" }

        val settings = runCatching {
            val process = Runtime.getRuntime().exec(arrayOf("getprop"))
            process.inputStream.bufferedReader().readLines().also { process.waitFor() }
        }.getOrNull().orEmpty()
            .filter { INTEREST.containsMatchIn(it) || it.contains("bluetooth", ignoreCase = true) }
            .sortedBy { if (INTEREST.containsMatchIn(it)) 0 else 1 }
        parts += "settings: " + settings.take(14).joinToString("\n  ").ifEmpty { "-" }
        return parts.joinToString("\n")
    }

    private fun errno(e: ErrnoException): String = OsConstants.errnoName(e.errno) ?: "errno ${e.errno}"

    /** "crw-rw----" from a stat mode. */
    private fun modeString(mode: Int): String {
        val type = when {
            OsConstants.S_ISCHR(mode) -> 'c'
            OsConstants.S_ISBLK(mode) -> 'b'
            OsConstants.S_ISDIR(mode) -> 'd'
            OsConstants.S_ISLNK(mode) -> 'l'
            else -> '-'
        }
        val letters = "rwxrwxrwx"
        return type + (0 until 9).joinToString("") { i -> if (mode and (1 shl (8 - i)) != 0) letters[i].toString() else "-" }
    }

    /** Android's fixed ids by name (system/core android_filesystem_config.h); others as numbers. */
    private fun owner(id: Int): String = when (id) {
        0 -> "root"
        1000 -> "system"
        1001 -> "radio"
        1002 -> "bluetooth"
        1003 -> "graphics"
        1005 -> "audio"
        1013 -> "media"
        1021 -> "gps"
        1041 -> "audioserver"
        2000 -> "shell"
        3001 -> "net_bt_admin"
        3002 -> "net_bt"
        else -> id.toString()
    }
}
