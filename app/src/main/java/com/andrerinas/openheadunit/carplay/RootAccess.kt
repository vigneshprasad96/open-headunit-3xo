package com.andrerinas.openheadunit.carplay

import android.content.Context
import android.provider.Settings
import com.andrerinas.openheadunit.carplay.console.ConsoleShell
import com.andrerinas.openheadunit.utils.AppLog
import com.shilapi.xcertplay.adb.AdbKeys
import com.shilapi.xcertplay.adb.LocalAdb
import java.io.ByteArrayOutputStream

/**
 * Root on the 3XO's head unit (2.6.5, experimental). Its Android is an engineering build (ro.build.type=eng,
 * ro.debuggable=1, SELinux permissive) with Android's own /system/xbin/su, which refuses apps but lets the
 * ADB shell become root. ADB is off on the unit, so: the driver turns on USB debugging once, this app
 * opens adbd on 127.0.0.1:5555 (setprop works from an app while SELinux is permissive), the unit asks
 * "Allow debugging?" once, and from then on commands run as root through that local ADB (`su 0`).
 *
 * What it is for: the car hotspot is 2.4 GHz (XR829) and Android 10 has no way to add the Apple device
 * tag an iPhone looks for before it joins a CarPlay hotspot by itself. As root, hostapd_cli adds it to
 * the running hotspot ([applyAppleTag]) and reads its real channel ([readChannel]) for the Wi-Fi
 * details sent to the iPhone. Nothing is written to a file: a hotspot restart drops the tag again, so it
 * is applied at every start while [appleTag] is on.
 */
object RootAccess {
    private const val PREFS = "oh_root"
    private const val KEY_ROOT_OK = "root_ok"
    private const val KEY_APPLE_TAG = "apple_tag"
    private const val KEY_USB_CONFIG_BEFORE = "usb_config_before"
    private const val SHELL_MS = 8_000

    /**
     * DiPlay's Apple device element (HotspotJoinElement.apple5Ghz: element 221, payload 00a0400000020021),
     * written as hostapd's vendor_elements hex: dd, length 8, the payload. DiPlay verified it on 5 GHz only.
     */
    const val APPLE_TAG = "dd0800a0400000020021"

    /** Finds hostapd's config and control socket, then runs the hostapd_cli arguments in "$@"-style [args]. */
    private fun hostapd(args: String) = """
        H=${'$'}(pidof hostapd | cut -d' ' -f1)
        CONF=${'$'}(tr '\0' '\n' < /proc/${'$'}H/cmdline 2>/dev/null | grep '\.conf${'$'}' | tail -1)
        [ -z "${'$'}CONF" ] && CONF=${'$'}(grep -l -r '^ssid=' /data/vendor/wifi /data/misc/wifi 2>/dev/null | grep '\.conf${'$'}' | head -1)
        CTRL=${'$'}(grep -h '^ctrl_interface=' ${'$'}CONF 2>/dev/null | head -1 | cut -d= -f2- | sed 's/^DIR=//; s/ .*//')
        [ -z "${'$'}CTRL" ] && for p in /data/vendor/wifi/hostapd/ctrl /data/misc/wifi/hostapd /var/run/hostapd; do [ -e ${'$'}p ] && CTRL=${'$'}p && break; done
        hostapd_cli ${'$'}{CTRL:+-p ${'$'}CTRL} -i wlan0 $args
    """.trimIndent()

    fun rootWorked(context: Context): Boolean = prefs(context).getBoolean(KEY_ROOT_OK, false)

    fun appleTag(context: Context): Boolean = prefs(context).getBoolean(KEY_APPLE_TAG, false)

    fun setAppleTag(context: Context, on: Boolean) = prefs(context).edit().putBoolean(KEY_APPLE_TAG, on).apply()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    sealed class Check(val lines: List<String>) {
        class NeedsUsbDebugging(lines: List<String>) : Check(lines)
        /** 2.6.6: debugging was switched on through the system flags; it takes effect at the next start. */
        class RestartNeeded(lines: List<String>) : Check(lines)
        class NeedsApproval(lines: List<String>) : Check(lines)
        class NoAdb(lines: List<String>) : Check(lines)
        class NoRoot(lines: List<String>) : Check(lines)
        class Root(lines: List<String>, val channel: Int?) : Check(lines)
    }

    /**
     * The driver's "Check root access": each step logged, so a drive log shows how far it got. May show
     * the unit's "Allow debugging?" prompt. Off the main thread.
     */
    fun check(context: Context): Check {
        val app = context.applicationContext
        val lines = ArrayList<String>()
        fun note(line: String) { lines.add(line); AppLog.i("Root: $line") }
        val debugging = Settings.Global.getInt(app.contentResolver, Settings.Global.ADB_ENABLED, 0)
        note("USB debugging is ${if (debugging == 1) "on" else "off"}")
        if (debugging != 1) {
            // 2.6.6: Developer options is password-locked on this unit. Android 10 turns USB debugging on at
            // boot when persist.sys.usb.config names adb (AdbService.initAdbState), and with SELinux permissive
            // this app may set that flag itself, plus the network port adbd listens on.
            val result = switchOnDebuggingFlags(app)
            note("debugging flags: " + result.replace('\n', ' ').trim())
            return if (Regex("usb=[^ ]*adb").containsMatchIn(result) && result.contains("port=5555"))
                Check.RestartNeeded(lines) else Check.NeedsUsbDebugging(lines)
        }
        note("opening ADB on 127.0.0.1:5555: " + openAdb().replace('\n', ' ').trim())
        val access = runCatching { LocalAdb(AdbKeys.load(app)).use { it.connect(mayAsk = true) } }
            .getOrElse { note("ADB failed: ${it.javaClass.simpleName} ${it.message}"); LocalAdb.Access.UNREACHABLE }
        note("ADB answer: $access")
        when (access) {
            LocalAdb.Access.READY -> Unit
            LocalAdb.Access.NOT_APPROVED -> return Check.NeedsApproval(lines)
            else -> return Check.NoAdb(lines)
        }
        // 2.6.7: the unit's su is not setuid ("su: setgid failed" in the 2.6.6 log), so it never becomes root.
        // On this debuggable build adbd itself can run as root (what `adb root` does): service.adb.root=1.
        val adbdRoot = ensureAdbdRoot(app) { note(it) }
        val id = if (adbdRoot) shell(app, "id") else shell(app, "su 0 id")
        note((if (adbdRoot) "adbd as root, id: " else "su 0 id: ") + id?.trim())
        if (id?.contains("uid=0") != true) {
            prefs(app).edit().putBoolean(KEY_ROOT_OK, false).apply()
            return Check.NoRoot(lines)
        }
        prefs(app).edit().putBoolean(KEY_ROOT_OK, true).apply()
        // The hotspot's setup, without its password.
        root(app, hostapd("status") + "\necho conf=${'$'}CONF ctrl=${'$'}CTRL\n" +
            "grep -v -i -E 'passphrase|psk|password|key' ${'$'}CONF 2>/dev/null | head -40")
            ?.lines()?.filter { it.isNotBlank() }?.forEach { note("hostapd: $it") }
        val channel = readChannel(app)
        note("hotspot channel: ${channel ?: "unknown"}")
        return Check.Root(lines, channel)
    }

    /**
     * Sets persist.sys.usb.config to the current value plus adb, and persist.adb.tcp.port to 5555, keeping
     * the value before for [switchOffDebuggingFlags]. Both survive a restart; what getprop says after.
     */
    private fun switchOnDebuggingFlags(context: Context): String {
        val before = getprop("persist.sys.usb.config")
        // Nothing is changed (or saved to restore) when the shell or getprop does not answer.
        if (before.startsWith("could not run") || before.contains(' ')) return "getprop failed: $before"
        if (!prefs(context).contains(KEY_USB_CONFIG_BEFORE)) prefs(context).edit().putString(KEY_USB_CONFIG_BEFORE, before).apply()
        val wanted = when {
            before.contains("adb") -> before
            before.isBlank() || before == "none" -> "mtp,adb"
            else -> "$before,adb"
        }
        return sh("setprop persist.sys.usb.config $wanted; setprop persist.adb.tcp.port 5555; " +
            "setprop service.adb.tcp.port 5555; sleep 1; " +
            "echo usb=\$(getprop persist.sys.usb.config) port=\$(getprop persist.adb.tcp.port) adbd=\$(getprop init.svc.adbd)")
    }

    /** Undoes [switchOnDebuggingFlags]: the USB setting as it was, no network port. Applies fully at the next start. */
    fun switchOffDebuggingFlags(context: Context): String {
        val before = prefs(context).getString(KEY_USB_CONFIG_BEFORE, null) ?: "none"
        val out = sh("setprop persist.sys.usb.config ${before.ifBlank { "none" }}; setprop persist.adb.tcp.port ''; " +
            "setprop service.adb.tcp.port ''; " +
            "echo usb=\$(getprop persist.sys.usb.config) port=\$(getprop persist.adb.tcp.port)")
        prefs(context).edit().remove(KEY_USB_CONFIG_BEFORE).putBoolean(KEY_ROOT_OK, false).putBoolean(KEY_APPLE_TAG, false).apply()
        AppLog.i("Root: debugging switched off again: ${out.trim()}")
        return out
    }

    /** Whether this app switched debugging on (and can switch it off again). */
    fun debuggingFlagsSet(context: Context): Boolean = prefs(context).contains(KEY_USB_CONFIG_BEFORE)

    private fun getprop(name: String): String = sh("getprop $name").trim()

    private fun sh(command: String): String {
        val sink = ByteArrayOutputStream()
        runCatching { ConsoleShell.run(listOf("/system/bin/sh", "-c", command), 8, sink) }
            .onFailure { return "could not run: ${it.message}" }
        return sink.toString().lines().filterNot { it.startsWith("[exit") || it.startsWith("[stopped") }.joinToString("\n")
    }

    /** adbd on TCP 5555, started from this app; works while SELinux is permissive. What getprop says after. */
    private fun openAdb(): String {
        val sink = ByteArrayOutputStream()
        runCatching {
            ConsoleShell.run(listOf("/system/bin/sh", "-c",
                "[ \"\$(getprop service.adb.tcp.port)\" = 5555 ] && [ \"\$(getprop init.svc.adbd)\" = running ] || " +
                    "{ setprop service.adb.tcp.port 5555; setprop ctl.restart adbd; sleep 2; }; " +
                    "echo adbd=\$(getprop init.svc.adbd) port=\$(getprop service.adb.tcp.port)"), 8, sink)
        }.onFailure { return "could not run: ${it.message}" }
        return sink.toString()
    }

    /** A command as the ADB shell user; null without an approved ADB. Never asks for approval. */
    private fun shell(context: Context, command: String): String? = runCatching {
        LocalAdb(AdbKeys.load(context)).use { adb ->
            if (adb.connect(mayAsk = false) != LocalAdb.Access.READY) null else adb.shell(command, SHELL_MS)
        }
    }.getOrNull()

    /**
     * Whether the unit's adbd runs as root, restarting it as root when it does not: service.adb.root=1
     * (set from this app and from the ADB shell; SELinux is permissive) and an adbd restart. adbd keeps
     * root until the unit restarts, so this runs again at every start. [log] gets each step.
     */
    fun ensureAdbdRoot(context: Context, log: (String) -> Unit = {}): Boolean {
        if (shell(context, "id")?.contains("uid=0") == true) return true
        // 2.6.8: first the way `adb root` asks, adbd's own "root:" service. It answers in words
        // ("restarting adbd as root", "adbd cannot run as root in production builds", ...) and restarts.
        val reply = runCatching {
            LocalAdb(AdbKeys.load(context)).use { adb ->
                if (adb.connect(mayAsk = false) == LocalAdb.Access.READY) adb.service("root:", SHELL_MS) else "no ADB"
            }
        }.getOrElse { "${it.javaClass.simpleName} ${it.message}" }
        log("adb root answered: ${reply?.trim()?.ifEmpty { "(nothing)" } ?: "(link closed)"}")
        if (waitForRoot(context, log)) return true
        // Then the property by hand, from this app and from the ADB shell (SELinux is permissive).
        log("setting service.adb.root by hand: " + sh("setprop service.adb.root 1; setprop ctl.restart adbd; echo root=\$(getprop service.adb.root) adbd=\$(getprop init.svc.adbd)").trim())
        runCatching { shell(context, "setprop service.adb.root 1; setprop ctl.restart adbd") }
        if (waitForRoot(context, log)) return true
        log("adbd still not root: service.adb.root=${getprop("service.adb.root")}, adbd=${getprop("init.svc.adbd")}, " +
            "ro.debuggable=${getprop("ro.debuggable")}, shell says ${shell(context, "id; ls -l /system/bin/adbd /apex/com.android.adbd/bin/adbd 2>/dev/null")?.replace('\n', ' ')}")
        return false
    }

    private fun waitForRoot(context: Context, log: (String) -> Unit): Boolean {
        repeat(8) {
            Thread.sleep(1_000)
            val id = shell(context, "id")
            if (id?.contains("uid=0") == true) {
                log("adbd runs as root after ${it + 1} s")
                return true
            }
            if (it == 7) log("after 8 s the ADB shell is ${id?.trim() ?: "not reachable"}")
        }
        return false
    }

    /** A command as the ADB shell user (2.7.0: the unit's Wi-Fi log); null without an approved local ADB. */
    fun shellCommand(context: Context, command: String, timeoutMs: Int = 20_000, mayAsk: Boolean = false): String? = runCatching {
        LocalAdb(AdbKeys.load(context)).use { adb ->
            if (adb.connect(mayAsk) != LocalAdb.Access.READY) null else adb.shell(command, timeoutMs)
        }
    }.getOrNull()

    /** [script] as root: straight through adbd when it runs as root, else `su 0 sh -c`; null without root. */
    fun root(context: Context, script: String): String? =
        if (ensureAdbdRoot(context)) shell(context, script)
        else shell(context, "su 0 sh -c '" + script.replace("'", "'\\''") + "'")

    /** The running hotspot's channel from hostapd; null when unknown. */
    fun readChannel(context: Context): Int? {
        val out = root(context, hostapd("status")) ?: return null
        return channelFrom(out)
    }

    /**
     * [readChannel] for CarPlay's start: only when adbd already runs as root (set at the unit's start),
     * never restarting it, so a connection is not held up. Null otherwise.
     */
    fun readChannelQuick(context: Context): Int? {
        if (shell(context, "id")?.contains("uid=0") != true) return null
        val out = shell(context, hostapd("status")) ?: return null
        return channelFrom(out)
    }

    /**
     * For unit-check.txt: who the local adbd runs as and, when that is root already, the hotspot's status
     * and files (no passwords). Never restarts adbd or waits.
     */
    fun quickReport(context: Context): String {
        val id = shell(context, "id") ?: return "local ADB: not reachable or not allowed"
        if (!id.contains("uid=0")) return "local ADB runs as: ${id.trim()} (not root now)"
        val out = shell(context, "id; getenforce; " + hostapd("status") + "\necho conf=${'$'}CONF ctrl=${'$'}CTRL\n" +
            "ls -la /data/vendor/wifi /data/vendor/wifi/hostapd /data/misc/wifi 2>&1 | head -40\n" +
            "grep -v -i -E 'passphrase|psk|password|key' ${'$'}CONF 2>/dev/null | head -60")
        return out ?: "root shell did not answer"
    }

    /** "channel=6" or "freq=2437" in `hostapd_cli status`; null when neither is there. */
    internal fun channelFrom(status: String): Int? {
        Regex("""(?m)^channel=(\d+)""").find(status)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }?.let { return it }
        val freq = Regex("""(?m)^freq=(\d+)""").find(status)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        return channelOfFrequency(freq)
    }

    private fun channelOfFrequency(freq: Int): Int? = when (freq) {
        2484 -> 14
        in 2412..2472 -> (freq - 2407) / 5
        in 5000..5900 -> (freq - 5000) / 5
        else -> null
    }

    /**
     * 2.6.9: the hotspot's channel from Android's own Wi-Fi report (`dumpsys wifi`), which the ADB shell
     * user may read without root. Android 10 logs the frequency hostapd reported ("mReportedFrequency"),
     * later versions a SoftApInfo; a configured channel counts only when it is not 0 (auto).
     */
    internal fun channelFromWifiDump(dump: String): Int? {
        val frequency = listOf(
            Regex("""mReportedFrequency\s*[:=]\s*(\d{4})"""),
            Regex("""SoftApInfo\{[^}]*frequency\s*=\s*(\d{4})"""),
            Regex("""(?i)soft ?ap[^\n]*frequency\s*[:=]\s*(\d{4})"""),
        ).firstNotNullOfOrNull { it.find(dump)?.groupValues?.get(1)?.toIntOrNull() }
        frequency?.let(::channelOfFrequency)?.let { return it }
        return Regex("""apChannel\s*[:=]\s*(\d+)""").find(dump)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
    }

    /**
     * The car hotspot's channel for the iPhone's Wi-Fi details, as fast as it answers: hostapd when adbd
     * is root, else Android's Wi-Fi report through the ADB shell (no root needed). Null when neither works.
     */
    fun channelForIphone(context: Context): Int? {
        val id = shell(context, "id") ?: return null
        if (id.contains("uid=0")) shell(context, hostapd("status"))?.let(::channelFrom)?.let { return it }
        val dump = shell(context, "dumpsys wifi 2>&1 | grep -i -E 'ReportedFrequency|SoftApInfo|apChannel|apBand|SoftApManager' | head -20")
            ?: return null
        val channel = channelFromWifiDump(dump)
        AppLog.i("Root: hotspot channel from Android's Wi-Fi report: ${channel ?: "not found"} (" +
            dump.lines().filter { it.isNotBlank() }.take(6).joinToString(" | ") { it.trim().take(120) } + ")")
        return channel
    }

    /** Adds [APPLE_TAG] to the running hotspot's beacons. What hostapd answered, or null without root. */
    fun applyAppleTag(context: Context): String? {
        val out = root(context, hostapd("set vendor_elements $APPLE_TAG") + "\n" + hostapd("update_beacon")) ?: return null
        val answer = out.lines().filter { it.isNotBlank() }.joinToString(" / ")
        AppLog.i("Root: Apple tag on the car hotspot: $answer")
        return answer
    }
}
