package com.andrerinas.openheadunit.carplay

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.andrerinas.openheadunit.carplay.console.ConsoleShell
import java.io.ByteArrayOutputStream

/**
 * unit-check.txt in "Copy logs to USB" (2.6.4): what the head unit is, read without the laptop console
 * (which would not connect in the car). Read-only: every command only reads (getprop, ls, cat of
 * /proc and /sys, `su -c id`), nothing is written or changed.
 *
 * It answers: can the unit be rooted (build type, su, adbd root, SELinux), why does it boot in full
 * each time (power and sleep settings, TopWay's own), and what is its Wi-Fi (chip, driver, bands,
 * hotspot channel, kernel modules), for an Apple tag in the hotspot or a USB Wi-Fi adapter.
 */
object UnitCheck {
    private const val TIMEOUT_S = 5
    private const val MAX_BYTES = 96 * 1024

    private val commands = listOf(
        "who am I" to "id; getenforce; cat /proc/uptime",
        "kernel" to "uname -a; cat /proc/version; cat /proc/cmdline",
        "root: build" to "getprop ro.build.type; getprop ro.build.tags; getprop ro.debuggable; getprop ro.secure; " +
            "getprop ro.adb.secure; getprop service.adb.root; getprop service.adb.tcp.port; getprop persist.adb.tcp.port; " +
            "getprop init.svc.adbd; getprop sys.usb.config; getprop ro.boot.verifiedbootstate; getprop ro.boot.flash.locked",
        "root: su" to "for f in /system/xbin/su /system/bin/su /sbin/su /su/bin/su /vendor/bin/su /system/xbin/daemonsu " +
            "/system/app/Superuser.apk /system/xbin/busybox /data/adb/magisk; do ls -l \$f 2>/dev/null; done; " +
            "echo which: \$(which su)",
        "root: su -c id" to "su -c id 2>&1 || su 0 id 2>&1",
        "boot timing" to "getprop | grep -i -E 'boottime|boot_completed|bootanim|sys.boot|fastboot|quickboot|quick_boot|hibernat|suspend|standby|sleep|acc'",
        "power" to "cat /sys/power/state; cat /sys/power/mem_sleep; cat /sys/power/autosleep; cat /sys/power/wake_lock 2>&1 | head -c 2000",
        "topway sysfs" to "ls -la /sys/class/tw/ /sys/class/tw/misc/ 2>&1 | head -c 8000",
        "wifi interfaces" to "ls -l /sys/class/net/; ls -l /sys/class/net/wlan0/device/driver /sys/class/net/wlan0/device/ 2>&1; " +
            "cat /sys/class/net/wlan0/operstate; ip addr 2>&1 | head -c 4000",
        "wifi phy and bands" to "ls -l /sys/class/ieee80211/ 2>&1; which iw iwconfig iwlist wl hostapd_cli wpa_cli 2>&1; " +
            "iw list 2>&1 | head -c 12000; iw dev 2>&1",
        "wifi files" to "ls -la /vendor/etc/wifi /system/etc/wifi /data/vendor/wifi /data/vendor/wifi/hostapd /data/misc/wifi " +
            "/vendor/lib/modules /system/lib/modules /vendor/modules 2>&1 | head -c 12000",
        "kernel modules" to "cat /proc/modules 2>&1 | head -c 8000",
        "usb" to "ls -l /sys/bus/usb/devices/ 2>&1 | head -c 4000",
        "partitions" to "ls -l /dev/block/by-name/ /dev/block/platform/*/by-name/ 2>&1 | head -c 6000",
        "all properties" to "getprop",
    )

    fun report(context: Context): String = buildString {
        appendLine("Unit check, read only. Up %.0f s since the unit started.".format(SystemClock.elapsedRealtime() / 1000.0))
        for ((title, command) in commands) {
            appendLine()
            appendLine("===== $title: $command")
            append(run(command))
        }
        appendLine()
        appendLine("===== settings about power, sleep, boot and ACC")
        for (table in listOf("system", "global", "secure")) appendLine(settings(context, table))
        appendLine()
        appendLine("===== root through the unit's ADB: worked before = ${RootAccess.rootWorked(context)}, Apple tag on = ${RootAccess.appleTag(context)}")
        // 2.6.8: only what answers at once (never restarts adbd or waits).
        appendLine(runCatching { RootAccess.quickReport(context) }.getOrElse { "unreadable: $it" })
        appendLine()
        appendLine("===== the unit's Wi-Fi log now (2.7.0, through the local ADB shell)")
        appendLine(runCatching { RootAccess.shellCommand(context, "logcat -d -v time -b main,system 2>/dev/null | " +
            "grep -E 'hostapd|AP-STA|IEEE 802.11|4-Way|EAPOL|WPA:|deauth|disassoc|SoftAp|Tethering' | " +
            "grep -v -i -E 'OPENHU|xcertplay|diplay|passphrase|psk=|password|preSharedKey|key=' | tail -400") }.getOrNull() ?: "not readable")
        appendLine()
        appendLine("===== the car's own apps: skins (2.8.1, through the local ADB shell)")
        appendLine(runCatching { RootAccess.shellCommand(context, skinCommand) }.getOrNull() ?: "not readable")
        appendLine()
        appendLine("===== TopWay / system packages")
        runCatching {
            context.packageManager.getInstalledPackages(0).map { it.packageName }.sorted()
                .filter { it.startsWith("com.tw") || it.contains("topway", true) || it.contains("txz") || it.startsWith("com.android.settings") }
                .forEach { appendLine(it) }
        }.onFailure { appendLine("unreadable: ${it.javaClass.simpleName}") }
    }

    /** Reads only. Android keeps other apps' log lines from this app, but not from the shell. */
    internal val skinCommand = UnitSkins.Skin.values().joinToString("; ") { skin ->
        "echo '--- ${skin.app}'; pm path ${skin.app}; pm path ${skin.pack}; cmd overlay list 2>&1 | grep -A3 ${skin.app}; " +
            "dumpsys package ${skin.pack} 2>&1 | grep -i -E 'version|flags|overlay' | head -12"
    } + "; echo '--- idmap'; ls -l /data/resource-cache 2>&1 | head -40; echo '--- log'; " +
        "logcat -d -v time -b main,system,crash 2>/dev/null | grep -i -E 'idmap|overlay|com\\.tw\\.radio|skin\\.radio' | " +
        "grep -v -E 'OPENHU|xcertplay' | tail -250"

    private fun run(command: String): String {
        val sink = ByteArrayOutputStream()
        val outcome = runCatching { ConsoleShell.run(listOf("/system/bin/sh", "-c", command), TIMEOUT_S, sink) }
            .getOrElse { return "could not run: ${it.javaClass.simpleName} ${it.message}\n" }
        val bytes = sink.toByteArray()
        val text = String(bytes, 0, minOf(bytes.size, MAX_BYTES))
        return text + (if (text.endsWith("\n") || text.isEmpty()) "" else "\n") + outcome.summary(TIMEOUT_S) + "\n"
    }

    private val interesting = Regex("sleep|acc|boot|power|standby|fast|quick|shutdown|screen_off|hibern|suspend|wifi_ap|tether|hotspot", RegexOption.IGNORE_CASE)

    private fun settings(context: Context, table: String): String = runCatching {
        val rows = ArrayList<String>()
        context.contentResolver.query(Uri.parse("content://settings/$table"), arrayOf("name", "value"), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                if (interesting.containsMatchIn(name)) rows.add("$table/$name = ${c.getString(1)}")
            }
        }
        rows.sorted().joinToString("\n").ifEmpty { "$table: nothing matching" }
    }.getOrElse { "$table: unreadable (${it.javaClass.simpleName})" }

    /** For tests and the console: the commands, in order. */
    internal fun commandTitles(): List<String> = commands.map { it.first }
}
