package com.andrerinas.openheadunit.main.bento

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.TextView
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.main.synthwave.SynthwaveBackdropView
import java.util.Calendar

/**
 * What the Neon home (fragment_home_neon, the Synthwave theme in Apple CarPlay's manner, approved mock
 * "3 - Neon") draws beyond its XML: the neon card outlines (cyan into violet into hot pink, with a soft
 * glow), faint VHS scanlines over the scene, chrome type on the "Apple CarPlay" title and the radio
 * frequency, the greeting for the time of day, and the rail's shortcuts, which press the card they
 * stand for (so CarPlayHomeCard, HomeFragment and BentoHomeController keep the only click logic).
 */
object NeonDecor {

    private val CARDS = listOf(R.id.neon_rail, R.id.carplay_card, R.id.bento_music_card, R.id.bento_tile_radio)
    private val CHROME = listOf(R.id.neon_cp_title, R.id.bento_radio_freq)
    private val SHORTCUTS = listOf(
        R.id.neon_open_carplay to R.id.carplay_card,
        R.id.neon_rail_carplay to R.id.carplay_card,
        R.id.neon_rail_music to R.id.bento_music_card,
        R.id.neon_rail_radio to R.id.bento_tile_radio,
        R.id.neon_rail_aa to R.id.home_primary_card,
    )

    fun apply(root: View) {
        val density = root.resources.displayMetrics.density
        CARDS.forEach { id ->
            root.findViewById<View>(id)?.apply {
                background = NeonCardDrawable(density)
                setTag(R.id.neon_keep_background, true)
            }
        }
        // The mock's cards show the scene itself under their dark tint, not the other looks' frosted
        // glass (blurred and saturated, it turned them a pale haze on the unit), each with a halo:
        // box-shadow 0 0 18px pink 35%, 0 0 36px cyan 15%. Open CarPlay and the rail's CarPlay icon glow pink.
        root.findViewById<SynthwaveBackdropView>(R.id.bento_backdrop)?.let { backdrop ->
            backdrop.neonGrade = true
            backdrop.clearFrost()
            val pink = SynthwaveBackdropView.GlowLayer(0x59FF2E88, 18 * density)
            val cyan = SynthwaveBackdropView.GlowLayer(0x263BE8FF, 36 * density)
            CARDS.forEach { id -> root.findViewById<View>(id)?.let { backdrop.glow(it, 20 * density, pink, cyan) } }
            root.findViewById<View>(R.id.neon_open_carplay)?.let {
                backdrop.glow(it, 999 * density, SynthwaveBackdropView.GlowLayer(0x99FF2E88.toInt(), 18 * density))
            }
            root.findViewById<View>(R.id.neon_rail_carplay)?.let {
                backdrop.glow(it, 14 * density, SynthwaveBackdropView.GlowLayer(0xB3FF2E88.toInt(), 16 * density))
            }
        }
        // The rail's CarPlay status is two short lines under the time, not Aurora's boxed chip.
        root.findViewById<View>(R.id.bento_status_carplay)?.apply {
            background = null
            setTag(R.id.neon_keep_background, true)
        }
        // The Android Auto pill: its glass back (HomeUiHelper painted the theme's card over it already).
        root.findViewById<View>(R.id.home_primary_card)?.apply {
            setBackgroundResource(R.drawable.neon_pill_ghost)
            setTag(R.id.neon_keep_background, true)
        }
        root.findViewById<View>(R.id.neon_scanlines)?.background = ScanlineDrawable()
        CHROME.forEach { id -> root.findViewById<TextView>(id)?.let(::chrome) }
        root.findViewById<TextView>(R.id.neon_greeting)?.setText(greeting())
        SHORTCUTS.forEach { (from, to) ->
            root.findViewById<View>(from)?.setOnClickListener { root.findViewById<View>(to)?.performClick() }
        }
    }

    private fun greeting(): Int = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
        in 5..11 -> R.string.neon_greeting_morning
        in 12..16 -> R.string.neon_greeting_afternoon
        in 17..21 -> R.string.neon_greeting_evening
        else -> R.string.neon_greeting_night
    }

    /** Chrome type: the letters filled top to bottom with white, ice blue, a violet band, pink and white. */
    private fun chrome(text: TextView) {
        fun paint() {
            val height = text.height.takeIf { it > 0 }?.toFloat() ?: (text.textSize * 1.3f)
            text.paint.shader = LinearGradient(
                0f, 0f, 0f, height,
                intArrayOf(0xFFFFFFFF.toInt(), 0xFFCFE9FF.toInt(), 0xFF6A7BD1.toInt(), 0xFFF7C6FF.toInt(), 0xFFFFFFFF.toInt()),
                floatArrayOf(0f, 0.38f, 0.52f, 0.62f, 1f),
                Shader.TileMode.CLAMP,
            )
            text.invalidate()
        }
        text.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) paint()
        }
        paint()
    }
}

/**
 * A Neon card: the mock's dark see-through fill (rgba(10,4,22,.38)) under a cyan, violet and hot-pink
 * outline. Its halo is drawn behind it by SynthwaveBackdropView.glow (a drawable cannot paint outside
 * its view).
 */
class NeonCardDrawable(density: Float) : Drawable() {

    private val radius = 20f * density
    private val edgeWidth = 1.6f * density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = FILL }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = edgeWidth }
    private val rect = RectF()

    private companion object {
        const val FILL = 0x610A0416
        const val FILL_ALPHA = 0x61
    }

    override fun onBoundsChange(bounds: Rect) {
        rect.set(bounds)
        rect.inset(edgeWidth / 2f, edgeWidth / 2f)
        edge.shader = gradient(bounds)
    }

    private fun gradient(b: Rect) = LinearGradient(
        b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(),
        intArrayOf(0xFF3BE8FF.toInt(), 0xFF7B4DFF.toInt(), 0xFFFF2E88.toInt()),
        floatArrayOf(0f, 0.45f, 1f),
        Shader.TileMode.CLAMP,
    )

    override fun draw(canvas: Canvas) {
        canvas.drawRoundRect(rect, radius, radius, fill)
        canvas.drawRoundRect(rect, radius, radius, edge)
    }

    override fun setAlpha(alpha: Int) {
        fill.alpha = alpha * FILL_ALPHA / 255
        edge.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fill.colorFilter = colorFilter
        edge.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Faint VHS scanlines: one dark pixel row in every three. */
class ScanlineDrawable : Drawable() {

    private val paint = Paint().apply {
        val tile = Bitmap.createBitmap(1, 3, Bitmap.Config.ARGB_8888).apply { setPixel(0, 0, 0x1F000000) }
        shader = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }

    override fun draw(canvas: Canvas) {
        canvas.drawRect(bounds, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
