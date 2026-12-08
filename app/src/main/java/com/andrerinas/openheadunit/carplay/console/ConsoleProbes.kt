package com.andrerinas.openheadunit.carplay.console

import android.content.Context
import android.net.Uri
import com.andrerinas.openheadunit.connection.carkey.topway.TwUtilChannel
import java.io.File

/**
 * Laptop console probes for finding where the 3XO reports its headlights (2.5.4). The unit dims the
 * screen with them, but neither Android's brightness setting nor the backlight files the app reads moved
 * (2026-12-08), so the signal is somewhere else: a TopWay MCU message, a driver file, or a setting.
 *
 *  - /tw: listens on TopWay TWUtil message ids for t seconds and prints every message as it comes.
 *  - /watch: reads driver files and all Android settings every interval and prints what changes.
 *
 * Both only read, except /tw's optional single write (w=what,a,b), which the driver asks for by hand.
 */
internal object ConsoleProbes {

    private const val MAX_IDS = 1024
    private const val MAX_FILES = 400

    /** "0x101-0x1ff,513,0x301" as ids; null when it does not parse or names too many. */
    fun parseIds(text: String): ShortArray? {
        val out = ArrayList<Int>()
        for (part in text.split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
            val bounds = part.split('-', limit = 2).map { parseNumber(it.trim()) ?: return null }
            val from = bounds[0]
            val to = bounds.getOrElse(1) { from }
            if (from > to || from < 0 || to > 0xFFFF || out.size + (to - from + 1) > MAX_IDS) return null
            for (id in from..to) out.add(id)
        }
        return if (out.isEmpty()) null else ShortArray(out.size) { out[it].toShort() }
    }

    private fun parseNumber(s: String): Int? =
        if (s.startsWith("0x", ignoreCase = true)) s.substring(2).toIntOrNull(16) else s.toIntOrNull()

    fun tw(app: Context, request: ConsoleRequest, response: ConsoleResponse) {
        val ids = parseIds(request.query["ids"] ?: "0x100-0x1ff")
            ?: return response.fail(400, "ids: numbers or ranges like 0x101-0x1ff,513 (at most $MAX_IDS)")
        val seconds = request.int("t", 60, 1..600)
        val ctor = request.query["ctor"]?.toIntOrNull() ?: TwUtilChannel.workingCtor(app) ?: TwUtilChannel.NO_ARG
        val lock = Any()
        val started = System.currentTimeMillis()
        fun say(line: String) = synchronized(lock) { response.text(line + "\n") }
        val channel = TwUtilChannel("console-tw", ids, TwUtilChannel.ctorArgOf(ctor))
        // TWUtil may bind its delivery to the looper of the thread that builds it: open on the main thread.
        val error = onMain {
            channel.open(app) { what, a1, a2, obj ->
                say("%6.1fs what=%d (0x%X) arg1=%d (0x%X) arg2=%d obj=%s".format(
                    (System.currentTimeMillis() - started) / 1000.0, what, what, a1, a1, a2, describe(obj)))
            }
        }
        if (error != null) return response.fail(500, "TWUtil: $error")
        try {
            say("listening on ${ids.size} ids with ${TwUtilChannel.describeCtor(ctor)} for $seconds s; switch the headlights now")
            request.query["w"]?.let { w ->
                val args = w.split(',').mapNotNull { parseNumber(it.trim()) }
                if (args.size in 1..3) say("write(${args.joinToString()}) -> ${channel.write(*args.toIntArray())}")
                else say("w ignored: give what[,a[,b]]")
            }
            Thread.sleep(seconds * 1000L)
            say("done")
        } finally {
            onMain { channel.close() }
        }
    }

    private fun <T> onMain(block: () -> T): T {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return block()
        val result = java.util.concurrent.FutureTask(block)
        android.os.Handler(android.os.Looper.getMainLooper()).post(result)
        return result.get(10, java.util.concurrent.TimeUnit.SECONDS)
    }

    fun watch(app: Context, request: ConsoleRequest, response: ConsoleResponse) {
        val patterns = request.query["paths"]?.split(',')?.map { it.trim() }?.filter { it.startsWith("/") }
            ?.takeIf { it.isNotEmpty() } ?: DEFAULT_WATCH
        val seconds = request.int("t", 60, 1..600)
        val intervalMs = request.int("ms", 500, 100..5000).toLong()
        val files = patterns.flatMap(::glob).distinct().filter { it.isFile && it.canRead() }.take(MAX_FILES)
        val last = HashMap<String, String?>()
        fun snapshot(): Map<String, String?> {
            val now = LinkedHashMap<String, String?>()
            files.forEach { f -> now[f.path] = runCatching { f.readText().trim().take(120) }.getOrNull() }
            for (table in listOf("system", "global", "secure")) {
                runCatching {
                    app.contentResolver.query(Uri.parse("content://settings/$table"), arrayOf("name", "value"), null, null, null)
                }.getOrNull()?.use { rows ->
                    while (rows.moveToNext()) rows.getString(0)?.let { now["$table.$it"] = rows.getString(1) }
                }
            }
            return now
        }
        last.putAll(snapshot())
        response.text("watching ${files.size} files and ${last.size - files.size} settings every $intervalMs ms for $seconds s; " +
            "switch the headlights now\n")
        files.forEach { response.text("  ${it.path} = ${last[it.path]}\n") }
        val started = System.currentTimeMillis()
        while (System.currentTimeMillis() - started < seconds * 1000L) {
            Thread.sleep(intervalMs)
            val now = snapshot()
            for ((key, value) in now) {
                if (last[key] != value) {
                    response.text("%6.1fs %s: %s -> %s\n".format((System.currentTimeMillis() - started) / 1000.0, key, last[key], value))
                    last[key] = value
                }
            }
        }
        response.text("done\n")
    }

    /** Expands `*` within path segments (no `**`). */
    internal fun glob(pattern: String): List<File> {
        var current = listOf(File("/"))
        for (segment in pattern.split('/').filter { it.isNotEmpty() }) {
            current = if ('*' in segment) {
                val regex = Regex(segment.split('*').joinToString(".*") { Regex.escape(it) })
                current.flatMap { dir -> dir.listFiles()?.filter { regex.matches(it.name) }?.sortedBy { it.name }.orEmpty() }
            } else current.map { File(it, segment) }
            if (current.size > MAX_FILES * 4) current = current.take(MAX_FILES * 4)
        }
        return current
    }

    private fun describe(obj: Any?): String = when (obj) {
        null -> "null"
        is String -> "\"$obj\""
        is ByteArray -> "bytes[${obj.size}] " + obj.take(64).joinToString(" ") { "%02x".format(it.toInt() and 0xFF) }
        is IntArray -> "ints${obj.take(32)}"
        else -> obj.javaClass.simpleName + "{" + obj.javaClass.fields.joinToString { f ->
            "${f.name}=${runCatching { f.get(obj) }.getOrNull().let { if (it is ByteArray) "bytes[${it.size}]" else it }}"
        } + "}"
    }

    /** Where a dimmed screen could show: backlight, LEDs, Allwinner's display driver, TopWay's class. */
    private val DEFAULT_WATCH = listOf(
        "/sys/class/backlight/*/*",
        "/sys/class/leds/*/brightness",
        "/sys/class/disp/disp/attr/*",
        "/sys/class/pwm/*/*/duty_cycle",
        "/sys/class/pwm/*/pwm*/duty_cycle",
        "/sys/devices/virtual/tw/*/*",
        "/sys/class/tw/*/*",
        "/sys/class/gpio/gpio*/value",
        "/proc/tw/*",
    )
}
