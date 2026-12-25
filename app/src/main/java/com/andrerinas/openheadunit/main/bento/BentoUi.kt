package com.andrerinas.openheadunit.main.bento

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View

/** Small pieces every bento screen shares. */
object BentoUi {

    /**
     * A phone with no song details sends placeholders over Bluetooth ("Not Provided", "Unknown").
     * Those read as a song name, so they count as nothing.
     */
    fun songText(value: String?): String {
        val text = value.orEmpty().trim()
        return if (text.equals("Not Provided", ignoreCase = true) || text.equals("Unknown", ignoreCase = true) ||
            text.equals("<unknown>", ignoreCase = true)) "" else text
    }

    /** "1:42" from milliseconds. */
    fun formatTime(ms: Long): String {
        val total = ms.coerceAtLeast(0L) / 1000L
        return "%d:%02d".format(total / 60L, total % 60L)
    }

    /**
     * The album's colours across a whole view: the art shrunk to a few pixels and drawn back up with
     * filtering, a soft blur on any Android version for almost no work.
     */
    fun ambient(context: android.content.Context, bitmap: android.graphics.Bitmap): android.graphics.drawable.Drawable? =
        runCatching { android.graphics.Bitmap.createScaledBitmap(bitmap, 6, 6, true) }.getOrNull()?.let {
            android.graphics.drawable.BitmapDrawable(context.resources, it).apply { isFilterBitmap = true }
        }

    /** A slight press-in under a finger and a lift under a D-pad or rotary knob, the way a TV home answers. */
    @SuppressLint("ClickableViewAccessibility")
    fun addPressFeedback(view: View, focusScale: Float = 1.04f) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                // A view that is not pressable right now (the Now Playing card on Bluetooth) stays still.
                MotionEvent.ACTION_DOWN -> if (v.isClickable) v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(90).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
            }
            false
        }
        view.setOnFocusChangeListener { v, hasFocus ->
            val scale = if (hasFocus) focusScale else 1f
            v.animate().scaleX(scale).scaleY(scale).setDuration(140).start()
        }
    }
}
