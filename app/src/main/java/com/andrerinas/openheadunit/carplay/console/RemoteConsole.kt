package com.andrerinas.openheadunit.carplay.console

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import androidx.core.content.FileProvider
import com.andrerinas.openheadunit.BuildConfig
import com.andrerinas.openheadunit.carplay.CarModuleLine
import com.andrerinas.openheadunit.utils.AppLog
import java.io.File
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The laptop console (2.4.0): while the driver has it switched on, a laptop on the same Wi-Fi can
 * reach this app with the code shown on screen. It stands in for ADB, which this unit does not offer.
 *
 * Commands (all with `code=`; the Mac script `hu` wraps them):
 * - `GET /ping`: version, commit and the app's user id.
 * - `POST /sh?t=SECS` (body: a shell command): runs it as this app, streams the output. `/su` the same
 *   through `su -c`, for if the unit turns out to be rooted.
 * - `GET /listen?path=/dev/zj_bt_serial&t=SECS`: reads a device line live (read only, never writes).
 * - `GET /pull?path=…`: a file's bytes. `POST /push?name=…` (body: the file): saves into the app's
 *   console folder. `POST /install?name=….apk`: opens the installer for a pushed build.
 * - `POST /stop`: switches the console off.
 *
 * It runs only when switched on, stops by itself after two hours, and never starts on boot.
 */
object RemoteConsole {

    const val PORT = 47100
    private const val LIFETIME_MS = 2 * 60 * 60 * 1000L
    private const val CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789" // no 0/O, 1/I/L
    private const val MAX_PUSH = 300L * 1024 * 1024

    class Address(val ip: String, val iface: String)

    @Volatile private var server: ConsoleServer? = null
    @Volatile var code: String = ""
        private set
    @Volatile var startedAt: Long = 0L
        private set

    private val main = Handler(Looper.getMainLooper())
    private val autoStop = Runnable { stop("two hours passed") }
    private val listeners = mutableSetOf<() -> Unit>()

    val running: Boolean get() = server?.running == true
    val port: Int get() = server?.port ?: -1

    fun addListener(listener: () -> Unit) = synchronized(listeners) { listeners.add(listener) }
    fun removeListener(listener: () -> Unit) = synchronized(listeners) { listeners.remove(listener) }

    @Synchronized
    fun start(context: Context): Int {
        server?.takeIf { it.running }?.let { return it.port }
        val app = context.applicationContext
        val random = SecureRandom()
        val newCode = (1..8).map { CODE_ALPHABET[random.nextInt(CODE_ALPHABET.length)] }.joinToString("")
        val s = ConsoleServer(newCode, routes(app)) { AppLog.i("Laptop console: $it") }
        val port = s.start(PORT)
        server = s
        code = newCode
        startedAt = System.currentTimeMillis()
        main.removeCallbacks(autoStop)
        main.postDelayed(autoStop, LIFETIME_MS)
        AppLog.i("Laptop console: on, port $port, addresses ${addresses().joinToString { it.ip }}")
        notifyListeners()
        return port
    }

    @Synchronized
    fun stop(reason: String = "switched off") {
        val s = server ?: return
        s.stop()
        server = null
        code = ""
        main.removeCallbacks(autoStop)
        AppLog.i("Laptop console: off ($reason)")
        notifyListeners()
    }

    /** The unit's IPv4 addresses on Wi-Fi, its hotspot and Wi-Fi Direct (not loopback). */
    fun addresses(): List<Address> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { iface ->
                iface.inetAddresses.toList().filterIsInstance<Inet4Address>().map { Address(it.hostAddress ?: "", iface.name) }
            }
            .filter { it.ip.isNotEmpty() }
            .sortedBy { if (it.iface.startsWith("wlan")) 0 else 1 }
    }.getOrDefault(emptyList())

    /** "ABCD-2345" for the screen. */
    fun displayCode(): String = if (code.length == 8) code.substring(0, 4) + "-" + code.substring(4) else code

    private fun notifyListeners() {
        val copy = synchronized(listeners) { listeners.toList() }
        main.post { copy.forEach { runCatching { it() } } }
    }

    private fun routes(app: Context): Map<String, (ConsoleRequest, ConsoleResponse) -> Unit> = mapOf(
        "/ping" to { _, response ->
            response.text("ok ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) ${BuildConfig.GIT_SHA} " +
                "uid=${Process.myUid()} android=${Build.VERSION.RELEASE} model=${Build.MODEL}\n")
        },
        "/sh" to { request, response -> shell(listOf("sh", "-c"), request, response) },
        "/su" to { request, response -> shell(listOf("su", "-c"), request, response) },
        "/listen" to { request, response ->
            val path = request.query["path"] ?: "/dev/zj_bt_serial"
            val seconds = request.int("t", 45, 1..600)
            response.text("listening on $path for $seconds s (read only)\n")
            val last = CarModuleLine.watch(path, seconds * 1000L) { line -> response.text(line + "\n") }
            response.text(last + "\n")
        },
        "/pull" to { request, response ->
            val file = File(request.query["path"].orEmpty())
            when {
                !file.isFile -> response.fail(404, "not a file: ${file.path}")
                !file.canRead() -> response.fail(403, "this app cannot read ${file.path}")
                else -> {
                    val out = response.begin(200, "application/octet-stream", file.length())
                    file.inputStream().use { it.copyTo(out) }
                }
            }
        },
        "/push" to { request, response ->
            val name = request.query["name"].orEmpty()
            when {
                !name.matches(Regex("[A-Za-z0-9._-]{1,100}")) || name.startsWith(".") ->
                    response.fail(400, "name must be letters, digits, dot, dash or underscore")
                request.length <= 0 || request.length > MAX_PUSH -> response.fail(400, "body must be 1 byte to 300 MB")
                else -> {
                    val file = File(folder(app), name)
                    val digest = MessageDigest.getInstance("SHA-256")
                    FileOutputStream(file).use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val n = request.body.read(buffer)
                            if (n < 0) break
                            digest.update(buffer, 0, n)
                            out.write(buffer, 0, n)
                        }
                    }
                    val sha = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
                    response.text("saved ${file.path} ${file.length()} bytes sha256 $sha\n")
                }
            }
        },
        "/install" to { request, response ->
            val file = File(folder(app), request.query["name"].orEmpty())
            if (!file.isFile || !file.name.endsWith(".apk") || file.parentFile != folder(app)) {
                response.fail(404, "push the .apk first, then install it by the same name")
            } else {
                response.text(openInstaller(app, file) + "\n")
            }
        },
        // A broadcast from this app (the shell's `am` cannot send as an app): action, optional pkg,
        // and int extras as ei=name:value (repeatable, comma-separated) and string extras as es=name:value.
        "/bc" to { request, response ->
            val action = request.query["action"]
            if (action.isNullOrBlank()) {
                response.fail(400, "action is required")
            } else {
                val intent = android.content.Intent(action)
                request.query["pkg"]?.takeIf { it.isNotBlank() }?.let { intent.setPackage(it) }
                request.query["ei"]?.split(',')?.forEach { pair ->
                    val (k, v) = pair.split(':', limit = 2).let { it[0] to it.getOrNull(1) }
                    v?.toIntOrNull()?.let { intent.putExtra(k, it) }
                }
                request.query["es"]?.split(',')?.forEach { pair ->
                    val (k, v) = pair.split(':', limit = 2).let { it[0] to it.getOrNull(1) }
                    if (v != null) intent.putExtra(k, v)
                }
                app.sendBroadcast(intent)
                response.text("sent $intent extras=${intent.extras?.keySet()?.joinToString()}\n")
            }
        },
        // Android settings as this app reads them (the shell's `settings` cannot, as an app):
        // tables system/global/secure, optional filter q (substring of the name, case-insensitive).
        "/settings" to { request, response ->
            val q = request.query["q"].orEmpty()
            for (table in listOf("system", "global", "secure")) {
                runCatching {
                    app.contentResolver.query(android.net.Uri.parse("content://settings/$table"), arrayOf("name", "value"), null, null, null)
                }.getOrNull()?.use { rows ->
                    while (rows.moveToNext()) {
                        val name = rows.getString(0) ?: continue
                        if (q.isEmpty() || name.contains(q, ignoreCase = true)) response.text("$table.$name=${rows.getString(1)}\n")
                    }
                } ?: response.text("$table: not readable\n")
            }
        },
        // Finding the headlights (2.5.4): TopWay MCU messages live, and driver files and settings that change.
        "/tw" to { request, response -> ConsoleProbes.tw(app, request, response) },
        "/watch" to { request, response -> ConsoleProbes.watch(app, request, response) },
        // The headlight rule: without src, what is in force; src= sets it (empty clears), mask= and on= optional.
        "/headlight" to { request, response ->
            val sensor = com.andrerinas.openheadunit.main.horizon.HeadlightSensor
            val src = request.query["src"]
            response.text((if (src == null) sensor.describe() else sensor.setRule(app, src, request.query["mask"], request.query["on"])) + "\n")
        },
        "/stop" to { _, response ->
            response.text("console switching off\n")
            main.postDelayed({ stop("stopped from the laptop") }, 300)
        },
    )

    private fun shell(prefix: List<String>, request: ConsoleRequest, response: ConsoleResponse) {
        val command = request.query["cmd"] ?: request.bodyText()
        if (command.isBlank()) {
            response.fail(400, "send the command as the body (or cmd=)")
            return
        }
        val seconds = request.int("t", 30, 1..600)
        val outcome = ConsoleShell.run(prefix + command, seconds, response.begin())
        response.text("\n" + outcome.summary(seconds) + "\n")
    }

    private fun folder(app: Context): File =
        File(app.getExternalFilesDir(null) ?: app.filesDir, "console").apply { mkdirs() }

    /** Hands [apk] to Android's installer; the driver taps Install on the head unit. */
    private fun openInstaller(app: Context, apk: File): String {
        if (Build.VERSION.SDK_INT >= 26 && !app.packageManager.canRequestPackageInstalls()) {
            main.post {
                runCatching {
                    app.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            return "Android needs one permission first: on the head unit, allow \"Install unknown apps\" for this app " +
                "(the screen is open now), then run install again."
        }
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", apk)
        main.post {
            runCatching {
                app.startActivity(Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }.onFailure { AppLog.e("Laptop console: installer did not open", it) }
        }
        return "installer opened on the head unit for ${apk.name}: tap Install there. " +
            "If this build replaces the running app, the console stops; switch it on again afterwards."
    }
}
