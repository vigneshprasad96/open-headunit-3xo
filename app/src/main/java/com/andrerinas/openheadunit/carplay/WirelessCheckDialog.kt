package com.andrerinas.openheadunit.carplay

import android.app.Activity
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.widget.ScrollView
import android.widget.TextView
import com.andrerinas.openheadunit.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Runs [WirelessCheck] off the main thread and shows its answer: the verdict first (which Bluetooth
 * wireless CarPlay can start over, or that only USB works), then one line per check, marked
 * ✓ (fine), ! (to do), ✕ (cannot work) or i (for information). While it runs, the waiting dialog
 * says which step it is on: the whole check can take up to a minute.
 */
object WirelessCheckDialog {

    private const val OK = 0xFF4CD787.toInt()
    private const val WARN = 0xFFFFC24B.toInt()
    private const val FAIL = 0xFFFF6B6B.toInt()
    private const val INFO = 0xFF9AA4B2.toInt()
    private const val TEXT = 0xFFE6E8EE.toInt()

    fun show(activity: Activity, onClosed: () -> Unit = {}) {
        val intro = activity.getString(R.string.cpw_check_running)
        val waiting = MaterialAlertDialogBuilder(activity, R.style.DarkAlertDialog)
            .setTitle(R.string.cpw_check)
            .setMessage(intro)
            .setCancelable(false)
            .show()
        val main = Handler(Looper.getMainLooper())
        Thread({
            val result = runCatching {
                WirelessCheck.run(activity, onProgress = { step ->
                    main.post { runCatching { if (waiting.isShowing) waiting.setMessage("$intro\n\n$step") } }
                })
            }
            main.post {
                runCatching { waiting.dismiss() }
                if (activity.isFinishing || activity.isDestroyed) return@post
                val body = result.fold(::format) { error ->
                    SpannableStringBuilder(activity.getString(R.string.cpw_check_crashed, error.javaClass.simpleName))
                }
                val density = activity.resources.displayMetrics.density
                val text = TextView(activity).apply {
                    setText(body)
                    setTextColor(TEXT)
                    textSize = 14f
                    setLineSpacing(0f, 1.15f)
                    val pad = (22 * density).toInt()
                    setPadding(pad, pad / 2, pad, 0)
                }
                MaterialAlertDialogBuilder(activity, R.style.DarkAlertDialog)
                    .setTitle(R.string.cpw_check)
                    .setView(ScrollView(activity).apply { addView(text) })
                    .setPositiveButton(R.string.cpw_check_close, null)
                    .setOnDismissListener { onClosed() }
                    .show()
            }
        }, "carplay-wireless-check").start()
    }

    private fun format(result: WirelessCheck.Result): CharSequence {
        val out = SpannableStringBuilder()
        val verdictColor = color(result.verdict)
        out.appendStyled(result.summary, ForegroundColorSpan(verdictColor), StyleSpan(Typeface.BOLD), RelativeSizeSpan(1.1f))
        out.append("\n\n")
        for (row in result.rows) {
            out.appendStyled(mark(row.level) + "  ", ForegroundColorSpan(color(row.level)), StyleSpan(Typeface.BOLD))
            out.appendStyled(row.title, StyleSpan(Typeface.BOLD))
            out.append("\n")
            out.appendStyled(row.detail + "\n\n", ForegroundColorSpan(INFO))
        }
        return out
    }

    private fun mark(level: WirelessCheck.Level) = when (level) {
        WirelessCheck.Level.OK -> "✓"
        WirelessCheck.Level.WARN -> "!"
        WirelessCheck.Level.FAIL -> "✕"
        WirelessCheck.Level.INFO -> "i"
    }

    private fun color(level: WirelessCheck.Level) = when (level) {
        WirelessCheck.Level.OK -> OK
        WirelessCheck.Level.WARN -> WARN
        WirelessCheck.Level.FAIL -> FAIL
        WirelessCheck.Level.INFO -> INFO
    }

    private fun SpannableStringBuilder.appendStyled(text: String, vararg spans: Any) {
        val start = length
        append(text)
        spans.forEach { setSpan(it, start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
    }
}
