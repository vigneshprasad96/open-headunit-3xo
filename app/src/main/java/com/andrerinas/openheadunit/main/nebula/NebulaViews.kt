package com.andrerinas.openheadunit.main.nebula

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Outline
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import androidx.appcompat.widget.AppCompatTextView
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.app.BaseActivity
import com.andrerinas.openheadunit.main.theme.UiTheme
import kotlin.math.roundToInt

/** The page of a Nebula screen: one flat colour over the whole window, so the window's own background is not painted under it. */
class NebulaRootView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {

    init { setBackgroundColor(UiTheme.color(context, R.attr.nbBg)) }

    override fun isOpaque(): Boolean = true

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        activity()?.setOpaqueContent(true)
    }

    override fun onDetachedFromWindow() {
        activity()?.setOpaqueContent(false)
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
}

/** "8:15 PM" with the AM or PM small and quiet; whatever sets the time. */
class NebulaClockText @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : AppCompatTextView(context, attrs) {

    override fun setText(text: CharSequence?, type: BufferType?) {
        val plain = text?.toString()
        val space = plain?.lastIndexOf(' ') ?: -1
        if (plain == null || space <= 0 || text is Spanned) {
            super.setText(text, type)
            return
        }
        val styled = SpannableString(plain)
        styled.setSpan(RelativeSizeSpan(0.47f), space, plain.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        styled.setSpan(ForegroundColorSpan(UiTheme.color(context, R.attr.nbMuted)), space, plain.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        super.setText(styled, BufferType.SPANNABLE)
    }
}

/**
 * The home's right side: the radio's tile over a small phone tile, and the large phone card beside them.
 * Its three children are the radio, CarPlay and Android Auto, in that order. CarPlay is the large one;
 * with [androidAutoLarge] the two phones change places. Both always show.
 */
class NebulaTiles @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : ViewGroup(context, attrs) {

    private val gap = (16 * resources.displayMetrics.density).roundToInt()

    var androidAutoLarge = false
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    private fun smallWidth(total: Int) = ((total - gap) * SMALL_SHARE).roundToInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        val small = smallWidth(w)
        fun measure(view: View, width: Int, height: Int) = view.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        measure(radio(), small, (h - gap) / 2)
        measure(smallPhone(), small, (h - gap) / 2)
        measure(largePhone(), w - gap - small, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        val small = smallWidth(w)
        val half = (h - gap) / 2
        radio().layout(0, 0, small, half)
        smallPhone().layout(0, h - half, small, h)
        largePhone().layout(small + gap, 0, w, h)
    }

    private fun radio() = getChildAt(0)
    private fun largePhone() = getChildAt(if (androidAutoLarge) 2 else 1)
    private fun smallPhone() = getChildAt(if (androidAutoLarge) 1 else 2)

    private companion object {
        /** The mockup's 262 and 360. */
        const val SMALL_SHARE = 262f / 622f
    }
}

object NebulaUi {

    /** Rounds a cover: [radiusDp] corners, cut by the view's outline. */
    fun round(view: View, radiusDp: Float) {
        val radius = radiusDp * view.resources.displayMetrics.density
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) = outline.setRoundRect(0, 0, v.width, v.height, radius)
        }
        view.clipToOutline = true
    }

    /** Nebula's drawing of an icon the shared code names by its Synthwave drawable. */
    fun icon(id: Int): Int = when (id) {
        R.drawable.sw_ic_play -> R.drawable.nb_ic_play
        R.drawable.sw_ic_pause -> R.drawable.nb_ic_pause
        R.drawable.sw_ic_play_pause -> R.drawable.nb_ic_play_pause
        R.drawable.sw_ic_power -> R.drawable.nb_ic_power
        R.drawable.sw_ic_music -> R.drawable.nb_clover_note
        R.drawable.sw_ic_radio -> R.drawable.nb_clover_waves
        R.drawable.sw_ic_wifi -> R.drawable.nb_ic_wifi
        R.drawable.sw_ic_wifi_off -> R.drawable.nb_ic_wifi_off
        else -> id
    }
}

/** The top bar of a Nebula inner screen that has no top bar code of its own: back, the title and a clock kept current. */
class NebulaHeader(root: View, title: Int?, onBack: () -> Unit) {

    private val topBar = com.andrerinas.openheadunit.main.synthwave.Synthwave.TopBar(
        clock = root.findViewById(R.id.sw_header_clock), date = null,
        bluetooth = root.findViewById(R.id.sw_header_bt), wifi = root.findViewById(R.id.sw_header_wifi))
    private val clock: View = root.findViewById(R.id.sw_header_clock)
    private val tick = object : Runnable {
        override fun run() { topBar.render(); clock.postDelayed(this, 10_000L) }
    }

    init {
        title?.let { root.findViewById<android.widget.TextView>(R.id.sw_header_title).setText(it) }
        root.findViewById<View>(R.id.bento_back).setOnClickListener { onBack() }
    }

    fun start() { stop(); tick.run() }
    fun stop() { clock.removeCallbacks(tick) }
}
