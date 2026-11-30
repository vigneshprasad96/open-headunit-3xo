package com.andrerinas.openheadunit.main.bento

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.TextView
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.main.synthwave.SynthwaveBackdropView
import java.util.Calendar

/**
 * What the Neon home (fragment_home_neon, the Synthwave theme in Apple CarPlay's manner: approved mock
 * "3 - Neon", redesigned without its rail as "B - Clock in the card") draws beyond its XML: the neon card
 * outlines and halos, the scene's night grade, faint VHS scanlines, chrome type on the "Apple CarPlay"
 * title and the radio frequency, the time with a small "PM", the greeting for the time of day, the
 * sunset artwork while a song has none, and Open CarPlay, which presses the CarPlay card (so
 * CarPlayHomeCard, HomeFragment and BentoHomeController keep the only click logic).
 */
object NeonDecor {

    private val CARDS = listOf(R.id.carplay_card, R.id.bento_music_card, R.id.bento_tile_radio)
    private val CHROME = listOf(R.id.neon_cp_title, R.id.bento_radio_freq)
    private val SHORTCUTS = listOf(R.id.neon_open_carplay to R.id.carplay_card)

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
        // box-shadow 0 0 18px pink 35%, 0 0 36px cyan 15%. Open CarPlay glows pink. The scene is the
        // night-graded palm photo or the painted sunset (Themes: UiTheme.neonPainted).
        root.findViewById<SynthwaveBackdropView>(R.id.bento_backdrop)?.let { backdrop ->
            backdrop.neonGrade = true
            backdrop.clearFrost()
            val pink = SynthwaveBackdropView.GlowLayer(0x59FF2E88, 18 * density)
            val cyan = SynthwaveBackdropView.GlowLayer(0x263BE8FF, 36 * density)
            CARDS.forEach { id -> root.findViewById<View>(id)?.let { backdrop.glow(it, 20 * density, pink, cyan) } }
            root.findViewById<View>(R.id.neon_open_carplay)?.let {
                backdrop.glow(it, 999 * density, SynthwaveBackdropView.GlowLayer(0x99FF2E88.toInt(), 18 * density))
            }
        }
        // CarPlay's status is the layout's cyan chip, not Aurora's (CarPlayHomeCard.paintStatusChip).
        root.findViewById<View>(R.id.bento_status_carplay)?.setTag(R.id.neon_keep_background, true)
        root.findViewById<TextView>(R.id.bento_clock)?.let(::smallMeridiem)
        // Song titles as written, not the Synthwave look's capitals.
        root.findViewById<TextView>(R.id.bento_music_title)?.isAllCaps = false
        root.findViewById<View>(R.id.bento_music_art)?.apply {
            background = SunsetArtDrawable(density)
            val corner = 12 * density
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) =
                    outline.setRoundRect(0, 0, view.width, view.height, corner)
            }
            clipToOutline = true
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

    /**
     * The mock's "7:07 PM": the time large and "PM" (or "AM", before or after it as the locale writes
     * it) at a third of its size in the softer white, on the same line. TopBar rewrites the time every
     * few seconds, so this restyles each new text; with a watcher attached the TextView keeps its text
     * as an Editable, which takes spans in place.
     */
    private fun smallMeridiem(clock: TextView) {
        clock.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable) {
                s.getSpans(0, s.length, RelativeSizeSpan::class.java).forEach(s::removeSpan)
                s.getSpans(0, s.length, ForegroundColorSpan::class.java).forEach(s::removeSpan)
                val text = s.toString()
                val time = Regex("[0-9][0-9:.]*[0-9]").find(text) ?: return
                for (part in listOf(0 until time.range.first, time.range.last + 1 until text.length)) {
                    if (part.isEmpty() || text.substring(part.first, part.last + 1).isBlank()) continue
                    s.setSpan(RelativeSizeSpan(0.36f), part.first, part.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    s.setSpan(ForegroundColorSpan(0xB8FFFFFF.toInt()), part.first, part.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        })
        clock.text = clock.text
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
 * A Neon card: the mock's dark see-through fill (rgba(10,4,22,.42)) under a cyan, violet and hot-pink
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
        // rgba(10,4,22,.42): the redesign mock "B - Clock in the card" (the first mock had .38).
        const val FILL = 0x6B0A0416
        const val FILL_ALPHA = 0x6B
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

/**
 * The mock's artwork for a song without its own: a synthwave sunset, purple sky into pink and orange,
 * a pale sun low in the middle and dark stripes across it every 12dp. Under bento_music_art's image, so
 * real album art covers it.
 */
class SunsetArtDrawable(private val density: Float) : Drawable() {

    private val sky = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val sun = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFE08A.toInt() }
    private val stripe = Paint().apply { color = 0xD92A0F3F.toInt() }

    override fun onBoundsChange(bounds: Rect) {
        sky.shader = LinearGradient(0f, bounds.top.toFloat(), 0f, bounds.bottom.toFloat(),
            intArrayOf(0xFF1B0A33.toInt(), 0xFF5A1A6E.toInt(), 0xFFE2407F.toInt(), 0xFFFF9A4D.toInt()),
            floatArrayOf(0f, 0.45f, 0.70f, 1f), Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        canvas.drawRect(b, sky)
        val cx = b.exactCenterX()
        val cy = b.top + b.height() * 0.64f
        // CSS radial-gradient(circle at 50% 64%, sun 0 25%): a quarter of the way to the farthest corner.
        val reach = kotlin.math.hypot(b.width() / 2f, cy - b.top)
        canvas.drawCircle(cx, cy, reach * 0.25f, sun)
        var y = b.top + 9 * density
        while (y < b.bottom) {
            canvas.drawRect(b.left.toFloat(), y, b.right.toFloat(), y + 3 * density, stripe)
            y += 12 * density
        }
    }

    override fun setAlpha(alpha: Int) {
        sky.alpha = alpha
        sun.alpha = alpha
        stripe.alpha = alpha * 0xD9 / 255
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        sky.colorFilter = colorFilter
        sun.colorFilter = colorFilter
        stripe.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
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
