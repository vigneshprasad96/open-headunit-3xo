package com.andrerinas.openheadunit.connection.carkey.topway

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.andrerinas.openheadunit.utils.AppLog

/**
 * TopWay plays the sound of the app it calls the navigation app the way it plays voice prompts: on
 * the front speakers, mixed over the radio. This app registers as a navigation app (for the unit's
 * NAV button), and when TopWay's setting names it, all of its sound is mixed that way: Android
 * Auto and CarPlay music then come from the front speakers only (the known issue of 2.0.0).
 *
 * The fix is to name another navigation app in the unit's settings. Where TopWay keeps that choice
 * is not known: [probe] lists every Android setting and system property that names this app or
 * mentions navigation, for the reports, so that a later build can recognise it ([namesThisApp]) or
 * offer to switch it. Reading settings and properties needs no permission; nothing is written.
 *
 * Blocking (it reads three settings tables and runs getprop): call it off the main thread.
 */
object TopwayNavigationMix {

    data class Finding(val where: String, val name: String, val value: String) {
        override fun toString() = "$where.$name=$value"
    }

    private val NAV_WORDS = listOf("navi", "gps", "map")

    fun probe(context: Context): List<Finding> {
        val app = context.applicationContext
        val pkg = app.packageName
        val found = ArrayList<Finding>()
        for (table in listOf("system", "global", "secure")) {
            runCatching {
                app.contentResolver.query(Uri.parse("content://settings/$table"), arrayOf("name", "value"), null, null, null)
            }.getOrNull()?.use { rows ->
                while (rows.moveToNext()) {
                    val name = rows.getString(0) ?: continue
                    val value = rows.getString(1) ?: ""
                    if (value.contains(pkg) || NAV_WORDS.any { name.contains(it, ignoreCase = true) }) {
                        found += Finding(table, name, value.take(160))
                    }
                }
            }
        }
        runCatching {
            val process = Runtime.getRuntime().exec(arrayOf("getprop"))
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    // [name]: [value]
                    val name = line.substringAfter('[').substringBefore(']')
                    val value = line.substringAfterLast('[').substringBeforeLast(']')
                    if (value.contains(pkg) || NAV_WORDS.any { name.contains(it, ignoreCase = true) }) {
                        found += Finding("prop", name, value.take(160))
                    }
                }
            }
            process.destroy()
        }
        return found
    }

    /** The setting that names this app as TopWay's navigation app, if [probe] can tell. */
    fun namesThisApp(context: Context, findings: List<Finding> = probe(context)): Finding? {
        val pkg = context.packageName
        return findings.firstOrNull { f -> f.value.contains(pkg) && NAV_WORDS.any { f.name.contains(it, ignoreCase = true) } }
    }

    fun report(context: Context): String {
        val findings = probe(context)
        val named = namesThisApp(context, findings)
        return buildString {
            append("TopWay navigation mix: ")
            append(if (named != null) "this app is named by $named" else "no setting found that names this app")
            if (findings.isNotEmpty()) {
                append("\n  Navigation-related settings: ")
                append(findings.take(40).joinToString("; "))
            }
        }
    }

    /** Logs the probe once, so the app's own log export carries it too. */
    fun logOnce(context: Context) {
        Thread({ runCatching { AppLog.i(report(context)) } }, "topway-nav-probe").apply { isDaemon = true; start() }
    }

    /** The unit's settings, where the navigation app is chosen (TopWay: Car settings). */
    fun openSettings(context: Context): Boolean = runCatching {
        context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
}
