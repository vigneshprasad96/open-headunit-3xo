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
 */
object DriveLog {
    private const val DIR = "drive-logs"
    private const val ROTATE_KB = 4096
    private const val FILES = 4
    private const val KEEP_STARTS = 6
    private const val PID_FILE = "logcat.pid"

    @Volatile private var process: java.lang.Process? = null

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
                "logcat", "-v", "threadtime", "--pid=${Process.myPid()}",
                "-f", File(dir, "app.log").absolutePath, "-r", ROTATE_KB.toString(), "-n", FILES.toString(),
            ).redirectErrorStream(true).start()
            process = p
            pidOf(p)?.let { File(root, PID_FILE).writeText(it.toString()) }
            AppLog.i("DriveLog: saving this start's log to ${dir.absolutePath}")
        } catch (e: Exception) {
            AppLog.w("DriveLog: could not start logcat: ${e.message}")
        }
    }

    private fun stopPrevious(root: File) {
        val pid = runCatching { File(root, PID_FILE).readText().trim().toInt() }.getOrNull() ?: return
        // Only a logcat this app started: its command line says so.
        val cmd = runCatching { File("/proc/$pid/cmdline").readText() }.getOrDefault("")
        if (cmd.startsWith("logcat") && cmd.contains(DIR)) runCatching { Process.killProcess(pid) }
    }

    private fun prune(root: File) {
        val starts = root.listFiles { f -> f.isDirectory }?.sortedBy { it.name } ?: return
        starts.dropLast(KEEP_STARTS - 1).forEach { it.deleteRecursively() }
    }

    private fun pidOf(p: java.lang.Process): Int? = runCatching {
        p.javaClass.getDeclaredField("pid").apply { isAccessible = true }.getInt(p)
    }.getOrNull()
}
