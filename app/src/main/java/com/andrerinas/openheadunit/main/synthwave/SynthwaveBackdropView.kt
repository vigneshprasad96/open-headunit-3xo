package com.andrerinas.openheadunit.main.synthwave

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.view.ViewTreeObserver
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.app.BaseActivity
import com.andrerinas.openheadunit.main.theme.UiTheme

/**
 * The synthwave screens' background: the sunset coast of [SynthwaveScene].
 *
 * The mock's cards blur what is behind them (CSS backdrop-filter), which Android 8 cannot do. This
 * view does it for them: [frost] registers a card, and the view draws the blurred, more saturated
 * scene inside that card's rounded outline. The card's own translucent background goes on top, so
 * it reads as frosted glass.
 *
 * [fullBlur] draws the whole scene blurred, for the call screen.
 */
class SynthwaveBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var fullBlur = false
        set(value) { field = value; invalidate() }

    /** The Neon home's night-graded scene (SynthwaveScene.neonGrade) instead of the plain one. */
    var neonGrade = false
        set(value) { field = value; invalidate() }

    private val density = resources.displayMetrics.density
    private val glass = UiTheme.isGlass(context)
    private val aurora = UiTheme.isAurora(context)
    /** The cards' corner, so the frost fits under them. */
    private val cornerRadius = run {
        val value = TypedValue()
        if (context.theme.resolveAttribute(R.attr.uiCardRadius, value, true)) value.getDimension(resources.displayMetrics) else 14f * density
    }
    private val frosted = ArrayList<View>()
    private val frostRects = HashMap<View, RectF>()

    private val scenePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val frostPaint = SynthwaveScene.frostPaint()
    private val clip = Path()
    private val src = Rect()
    private val dst = Rect()
    private val myLocation = IntArray(2)
    private val itsLocation = IntArray(2)

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        if (updateFrostRects()) invalidate()
        true
    }

    /** Draws frosted glass under each of [cards] from now on. */
    fun frost(vararg cards: View) {
        cards.forEach { if (it !in frosted) frosted.add(it) }
        updateFrostRects()
        invalidate()
    }

    /** No frosted glass under any card any more: the Neon home's cards show the scene itself. */
    fun clearFrost() {
        frosted.clear()
        frostRects.clear()
        invalidate()
    }

    /** One colour of a [glow]: [blur] as in CSS box-shadow (px), [color] with its alpha. */
    class GlowLayer(val color: Int, val blur: Float)

    private class Glow(val corner: Float, val layers: List<GlowLayer>) {
        /** How far the halo reaches past the view: 1.5 x the widest blur (3 sigma). */
        val margin = kotlin.math.ceil(layers.maxOf { it.blur } * 1.5f).toInt()
        var bitmap: android.graphics.Bitmap? = null
    }

    private val glowing = LinkedHashMap<View, Glow>()
    private val glowRects = HashMap<View, RectF>()
    private val glowPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /**
     * A neon halo round [view] from now on, like CSS box-shadow: [layers] blurred around its rounded
     * outline ([corner]; a large value makes a pill), nothing under the view itself. Painted once per
     * size into a bitmap on a software canvas, where a blur draws on every Android version.
     */
    fun glow(view: View, corner: Float, vararg layers: GlowLayer) {
        // No recycle() of a replaced halo: a frame on the render thread may still draw it; GC frees it.
        glowing[view] = Glow(corner, layers.toList())
        updateFrostRects()
        invalidate()
    }

    private fun glowBitmap(glow: Glow, width: Int, height: Int): android.graphics.Bitmap? {
        if (width <= 0 || height <= 0) return null
        val m = glow.margin
        glow.bitmap?.let { if (it.width == width + 2 * m && it.height == height + 2 * m) return it }
        val bitmap = android.graphics.Bitmap.createBitmap(width + 2 * m, height + 2 * m, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val rect = RectF(m.toFloat(), m.toFloat(), (m + width).toFloat(), (m + height).toFloat())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        // CSS lists the top shadow first; paint from the bottom one up. CSS blur b = Gaussian sigma b/2.
        for (layer in glow.layers.asReversed()) {
            paint.color = layer.color
            val sigma = layer.blur / 2f
            paint.maskFilter = android.graphics.BlurMaskFilter(
                ((sigma - 0.5f) / 0.57735f).coerceAtLeast(0.5f), android.graphics.BlurMaskFilter.Blur.NORMAL)
            canvas.drawRoundRect(rect, glow.corner, glow.corner, paint)
        }
        paint.maskFilter = null
        paint.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)
        canvas.drawRoundRect(rect, glow.corner, glow.corner, paint)
        glow.bitmap = bitmap
        return bitmap
    }

    override fun isOpaque(): Boolean = true

    /** Redraws a Neon backdrop when the background is switched in Themes (photo or painted sunset). */
    private var sceneWatch: android.content.SharedPreferences.OnSharedPreferenceChangeListener? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(preDraw)
        // The scene covers the window, so the window's own background need not be painted under it.
        activity()?.setOpaqueContent(true)
        sceneWatch = UiTheme.watchNeonScene(context) { if (neonGrade) invalidate() }
    }

    override fun onDetachedFromWindow() {
        sceneWatch?.let { UiTheme.unwatchNeonScene(context, it) }
        sceneWatch = null
        activity()?.setOpaqueContent(false)
        viewTreeObserver.removeOnPreDrawListener(preDraw)
        super.onDetachedFromWindow()
    }

    private fun activity(): BaseActivity? {
        var c: Context? = context
        while (c is ContextWrapper) {
            if (c is Activity) return c as? BaseActivity
            c = c.baseContext
        }
        return null
    }

    /** Where each frosted card and glowing view sits over this view now. True when any moved, appeared or went away. */
    private fun updateFrostRects(): Boolean {
        if (frosted.isEmpty() && glowing.isEmpty()) return false
        getLocationInWindow(myLocation)
        val frostMoved = place(frosted, frostRects)
        val glowMoved = place(glowing.keys, glowRects)
        return frostMoved || glowMoved
    }

    /** Records in [rects] where each of [views] sits over this view (after getLocationInWindow(myLocation)). */
    private fun place(views: Collection<View>, rects: HashMap<View, RectF>): Boolean {
        var changed = false
        for (card in views) {
            if (!card.isShown || card.width == 0) {
                if (rects.remove(card) != null) changed = true
                continue
            }
            card.getLocationInWindow(itsLocation)
            val left = (itsLocation[0] - myLocation[0]).toFloat()
            val top = (itsLocation[1] - myLocation[1]).toFloat()
            val rect = rects.getOrPut(card) { changed = true; RectF() }
            if (rect.left != left || rect.top != top || rect.width() != card.width.toFloat() ||
                rect.height() != card.height.toFloat()) {
                rect.set(left, top, left + card.width, top + card.height)
                changed = true
            }
        }
        return changed
    }

    override fun onDraw(canvas: Canvas) {
        if (width == 0 || height == 0) return
        val scene = SynthwaveScene.get(resources, width, height, glass, aurora, neonGrade,
            painted = neonGrade && UiTheme.neonPainted(context))
        dst.set(0, 0, width, height)
        src.set(0, 0, scene.blurred.width, scene.blurred.height)
        if (fullBlur) {
            canvas.drawBitmap(scene.blurred, src, dst, frostPaint)
            return
        }
        canvas.drawBitmap(scene.sharp, 0f, 0f, scenePaint)
        for ((view, glow) in glowing) {
            val rect = glowRects[view] ?: continue
            val bitmap = glowBitmap(glow, rect.width().toInt(), rect.height().toInt()) ?: continue
            canvas.drawBitmap(bitmap, rect.left - glow.margin, rect.top - glow.margin, glowPaint)
        }
        for (rect in frostRects.values) {
            canvas.save()
            clip.reset()
            clip.addRoundRect(rect, cornerRadius, cornerRadius, Path.Direction.CW)
            canvas.clipPath(clip)
            canvas.drawBitmap(scene.blurred, src, dst, frostPaint)
            canvas.restore()
        }
    }
}
