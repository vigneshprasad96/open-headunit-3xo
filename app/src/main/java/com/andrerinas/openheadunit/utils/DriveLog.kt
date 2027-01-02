package com.andrerinas.openheadunit.utils

import android.content.Context
import android.os.Process
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps this app's log across the head unit's restarts (2.4.7).
 *
 * The 3XO's unit restarts with the ignition, and Android's log lives in memory, so every drive's
 * CarPlay log was gone before anyone could read it. At each app start this runs one `logcat`
 * writing this process's log to files/drive-logs/<start time>/ (rotating, [ROTATE_KB] x [FILES]),
 * keeps the last [KEEP_STARTS] starts, and stops the previous start's logcat if it is still alive.
 * The laptop console pulls them (`hu pull`).
 *
 * 2.5.6, after crashes that left nothing behind: the log now takes every process of this app's user,
 * not only this process, and the crash buffer too. A native crash's backtrace is written by the
 * crash_dump helper, which runs as this app but under another pid. More starts are kept, since each
 * crash is one more start. A Java crash is also written on its own to files/crashes/ ([installCrashFile]).
 *
 * 2.7.3: half the long drives had lost their first hour, connection attempts included, to that rotation.
 * Two more files now sit beside app.log: start.log, the start's first [START_LINES] lines, never
 * overwritten; and events.log, only the lines matching [EVENTS], for the whole drive.
 */
object DriveLog {
    private const val DIR = "drive-logs"
    private const val ROTATE_KB = 4096
    private const val FILES = 4
    private const val KEEP_STARTS = 15
    private const val CRASH_DIR = "crashes"
    private const val KEEP_CRASHES = 30
    private const val PID_FILE = "logcat.pid"
    private const val BUFFERS = "main,system,crash"
    internal const val START_LINES = 40_000

    /** Connection stages, Wi-Fi details and joins, FM, the radio, sound source, crashes. */
    internal const val EVENTS = "CONNECTION_DIAGNOSTIC|WifiJoinLog|0x570[23]|0x4301|0x4e0e|StartSession|" +
        "Connecting screen|FM with CarPlay|TopwayRadio|DriveLog|LogExport|[Hh]otspot|[Rr]etry|FATAL EXCEPTION|Fatal signal|" +
        // 2.8.1: the music fix, the Nebula screens, the radio on the home and the skin.
        "airplay clock|Music on connect|VpnControl|Self Mode's dummy VPN|Screen: |NebulaHome|could not be built|" +
        "HorizonLook|TwUtilChannel|UnitSkins|Bluetooth: |Now Playing: |Skipped [0-9]+ frames|" +
        // 2.8.3: the Android Auto search waiting for CarPlay, and letting go at switch-off.
        "Android Auto search|WakeLock|onTaskRemoved"

    @Volatile private var process: java.lang.Process? = null
    private val extra = ArrayList<java.lang.Process>()

    fun root(context: Context): File = File(context.getExternalFilesDir(null) ?: context.filesDir, DIR)

    @Synchronized
    fun start(context: Context) {
        if (process != null) return
        val root = root(context).apply { mkdirs() }
        stopPrevious(root)
        prune(root)
        val dir = File(root, SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())).apply { mkdirs() }
        try {
            val p = ProcessBuilder(
                "logcat", "-v", "threadtime", "-b", BUFFERS,
                "-f", File(dir, "app.log").absolutePath, "-r", ROTATE_KB.toString(), "-n", FILES.toString(),
            ).redirectErrorStream(true).start()
            process = p
            // Each on its own: a unit whose logcat lacks an option still keeps app.log.
            extraCommands(dir).forEach { command ->
                runCatching { extra.add(ProcessBuilder(command).redirectErrorStream(true).start()) }
                    .onFailure { AppLog.w("DriveLog: ${command.last()}: ${it.message}") }
            }
            File(root, PID_FILE).writeText((listOf(p) + extra).mapNotNull(::pidOf).joinToString("\n"))
            AppLog.i("DriveLog: ${com.andrerinas.openheadunit.BuildConfig.VERSION_NAME} (${com.andrerinas.openheadunit.BuildConfig.VERSION_CODE}) " +
                "saving this start's log to ${dir.absolutePath}")
        } catch (e: Exception) {
            AppLog.w("DriveLog: could not start logcat: ${e.message}")
        }
    }

    internal fun extraCommands(dir: File): List<List<String>> = listOf(
        listOf("logcat", "-v", "threadtime", "-b", BUFFERS, "-m", START_LINES.toString(),
            "-f", File(dir, "start.log").absolutePath),
        listOf("logcat", "-v", "threadtime", "-b", BUFFERS, "-e", EVENTS, "-r", "2048", "-n", "2",
            "-f", File(dir, "events.log").absolutePath),
    )

    /**
     * Writes each uncaught Java exception, with its thread and time, to files/crashes/<time>.txt before
     * the app dies, then hands it to the handler that was there before (Android's, which kills the app).
     */
    fun installCrashFile(context: Context) {
        val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, CRASH_DIR)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                dir.mkdirs()
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                val trace = java.io.StringWriter().also { error.printStackTrace(java.io.PrintWriter(it)) }
                File(dir, "$stamp.txt").writeText(
                    "time=$stamp thread=${thread.name} pid=${Process.myPid()} " +
                        "version=${com.andrerinas.openheadunit.BuildConfig.VERSION_NAME}\n$trace")
                dir.listFiles()?.sortedBy { it.name }?.dropLast(KEEP_CRASHES)?.forEach { it.delete() }
            }
            previous?.uncaughtException(thread, error)
        }
    }

    private fun stopPrevious(root: File) {
        val pids = runCatching { File(root, PID_FILE).readLines().mapNotNull { it.trim().toIntOrNull() } }.getOrNull() ?: return
        pids.forEach { pid ->
            // Only a logcat this app started: its command line says so.
            val cmd = runCatching { File("/proc/$pid/cmdline").readText() }.getOrDefault("")
            if (cmd.startsWith("logcat") && cmd.contains(DIR)) runCatching { Process.killProcess(pid) }
        }
    }

    private fun prune(root: File) {
        val starts = root.listFiles { f -> f.isDirectory }?.sortedBy { it.name } ?: return
        starts.dropLast(KEEP_STARTS - 1).forEach { it.deleteRecursively() }
    }

    private fun pidOf(p: java.lang.Process): Int? = runCatching {
        p.javaClass.getDeclaredField("pid").apply { isAccessible = true }.getInt(p)
    }.getOrNull()
}
