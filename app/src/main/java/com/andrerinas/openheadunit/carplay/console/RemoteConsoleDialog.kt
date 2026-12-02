package com.andrerinas.openheadunit.carplay.console

import android.app.Activity
import android.graphics.Typeface
import android.widget.TextView
import com.andrerinas.openheadunit.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Switches the laptop console on (if it is off) and shows what to type on the laptop: the head
 * unit's address and the code. "Switch off" stops it; "Keep on" leaves it running in the background.
 */
object RemoteConsoleDialog {

    fun show(activity: Activity, onClosed: () -> Unit = {}) {
        val error = runCatching { RemoteConsole.start(activity) }.exceptionOrNull()
        val density = activity.resources.displayMetrics.density
        val pad = (22 * density).toInt()
        val text = TextView(activity).apply {
            setTextColor(0xFFE6E8EE.toInt())
            textSize = 15f
            setLineSpacing(0f, 1.2f)
            setPadding(pad, pad / 2, pad, 0)
            setTextIsSelectable(true)
        }
        val dialog = MaterialAlertDialogBuilder(activity, R.style.DarkAlertDialog)
            .setTitle(R.string.console_title)
            .setView(text)
            .setPositiveButton(R.string.console_keep_on, null)
            .setNegativeButton(R.string.console_switch_off) { _, _ -> RemoteConsole.stop() }
            .setOnDismissListener { onClosed() }
            .create()
        val update: () -> Unit = {
            text.text = when {
                error != null -> activity.getString(R.string.console_failed, error.message ?: error.javaClass.simpleName)
                !RemoteConsole.running -> activity.getString(R.string.console_is_off)
                else -> describe(activity)
            }
            text.typeface = Typeface.DEFAULT
        }
        update()
        RemoteConsole.addListener(update)
        dialog.setOnDismissListener {
            RemoteConsole.removeListener(update)
            onClosed()
        }
        dialog.show()
    }

    private fun describe(activity: Activity): String {
        val port = RemoteConsole.port
        val addresses = RemoteConsole.addresses()
        val code = RemoteConsole.displayCode()
        if (addresses.isEmpty()) return activity.getString(R.string.console_no_wifi, code)
        val first = addresses.first()
        val list = addresses.joinToString("\n") { "  ${it.ip}:$port  (${it.iface})" }
        return activity.getString(R.string.console_on, list, code, "${first.ip}:$port", RemoteConsole.code)
    }

    /** The settings row's value. */
    fun status(activity: android.content.Context): String =
        if (!RemoteConsole.running) {
            activity.getString(R.string.console_desc)
        } else {
            val ip = RemoteConsole.addresses().firstOrNull()?.ip ?: "no Wi-Fi"
            activity.getString(R.string.console_status_on, "$ip:${RemoteConsole.port}", RemoteConsole.displayCode())
        }
}
