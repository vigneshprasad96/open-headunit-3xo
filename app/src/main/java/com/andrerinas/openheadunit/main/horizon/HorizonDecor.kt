package com.andrerinas.openheadunit.main.horizon

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import com.andrerinas.openheadunit.R

/**
 * Paints the Horizon home for day or dusk and keeps it so: the scene, the type, the glass. The
 * cards' content stays BentoHomeController's, CarPlayHomeCard's and HomeFragment's; this only owns
 * colours and backgrounds. CarPlay and Android Auto both always show (2.5.1): guessing the phone
 * from USB and Bluetooth was wrong too often, and the driver knows which phone is in the car.
 */
class HorizonDecor(private val root: View) {

    private val context = root.context
    private val density = context.resources.displayMetrics.density
    private var watcher: HorizonLook.Watcher? = null

    fun apply() {
        // Keep CarPlayHomeCard from repainting the CarPlay button's background with the other looks'.
        root.findViewById<View>(R.id.carplay_card)?.setTag(R.id.neon_keep_background, true)
        root.findViewById<View>(R.id.home_primary_card)?.setTag(R.id.neon_keep_background, true)
        watcher = HorizonLook.Watcher(context) { night -> paint(night) }.also { it.start() }
    }

    fun stop() {
        watcher?.stop(); watcher = null
    }

    private fun paint(night: Boolean) {
        root.findViewById<HorizonSceneView>(R.id.horizon_scene)?.night = night
        val text = if (night) INK_LIGHT else INK_DARK
        val soft = withAlpha(text, if (night) 0.78f else 0.72f)
        listOf(R.id.bento_clock, R.id.bento_music_title).forEach { root.findViewById<TextView>(it)?.setTextColor(text) }
        listOf(R.id.bento_date, R.id.carplay_title, R.id.bento_music_artist).forEach { root.findViewById<TextView>(it)?.setTextColor(soft) }
        listOf(R.id.bento_status_bt, R.id.bento_status_wifi, R.id.horizon_radio_icon, R.id.horizon_apps_icon,
            R.id.horizon_settings_icon, R.id.horizon_prev_icon, R.id.horizon_next_icon).forEach { tint(it, text) }

        // The phone's button: cream on dusk, ink on day
        val buttonBg = if (night) CREAM else INK_DARK
        val buttonInk = if (night) INK_DARK else CREAM
        root.findViewById<View>(R.id.carplay_card)?.background = pill(buttonBg, null).withRipple()
        root.findViewById<TextView>(R.id.horizon_carplay_label)?.setTextColor(buttonInk)
        tint(R.id.horizon_carplay_icon, buttonInk)

        // Glass: Now Playing, the round buttons
        root.findViewById<View>(R.id.bento_music_card)?.background = glass(night, 22f, strong = true)
        listOf(R.id.bento_tile_radio, R.id.bento_tile_more, R.id.bento_menu_button).forEach {
            root.findViewById<View>(it)?.background = glass(night, 18f, strong = false)
        }
        // Play: the bright disc on dusk, the dark one by day
        root.findViewById<View>(R.id.bento_music_play)?.background =
            GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(buttonBg) }
        tint(R.id.bento_music_play_icon, buttonInk)
        // Status dot
        root.findViewById<View>(R.id.horizon_status_dot)?.background =
            GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(READY) }
        // Android Auto: a glass pill beside the cream CarPlay one, in the scene's ink. HomeUiHelper
        // repaints its lines on every connection change; the tag tells it which colour to use.
        root.findViewById<View>(R.id.home_primary_card)?.apply {
            background = glass(night, 999f, strong = true)
            setTag(R.id.horizon_card_ink, text)
        }
        root.findViewById<View>(R.id.home_primary_content)?.apply {
            setPadding((14 * density).toInt(), paddingTop, (28 * density).toInt(), paddingBottom)
        }
        root.findViewById<TextView>(R.id.tv_aa_label)?.apply { setTextColor(text); textSize = 18f }
        root.findViewById<TextView>(R.id.aurora_aa_hint)?.setTextColor(soft)
        root.findViewById<View>(R.id.tv_aa_ring)?.background =
            GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(withAlpha(text, 0.14f)) }
        tint(R.id.tv_aa_icon, text)
        artPlaceholder(night)
    }

    /** A colour filter, not a tint list: it survives the controller swapping the icon (play / pause). */
    private fun tint(id: Int, color: Int) {
        root.findViewById<ImageView>(id)?.setColorFilter(color, android.graphics.PorterDuff.Mode.SRC_IN)
    }

    /** No album art: a crop of the scene (the sun and the palms) behind the art view, rounded. */
    private fun artPlaceholder(night: Boolean) {
        val art = root.findViewById<ImageView>(R.id.bento_music_art) ?: return
        val size = (48 * density).toInt()
        val wide = HorizonScene.render(size * 8 / 3, size, night)
        val crop = android.graphics.Bitmap.createBitmap(wide, (wide.width * 0.59f).toInt().coerceAtMost(wide.width - size), 0, size, size)
        art.background = androidx.core.graphics.drawable.RoundedBitmapDrawableFactory.create(context.resources, crop)
            .apply { cornerRadius = 12 * density }
        art.clipToOutline = true
        art.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) =
                outline.setRoundRect(0, 0, view.width, view.height, 12 * density)
        }
    }

    private fun glass(night: Boolean, radiusDp: Float, strong: Boolean) = GradientDrawable().apply {
        cornerRadius = radiusDp * density
        setColor(if (night) Color.argb(if (strong) 158 else 97, 22, 13, 32) else Color.argb(if (strong) 168 else 107, 255, 248, 240))
        setStroke((1 * density).toInt(), if (night) Color.argb(36, 255, 236, 220) else Color.argb(26, 80, 40, 50))
    }

    private fun pill(color: Int, stroke: Int?) = GradientDrawable().apply {
        cornerRadius = 999 * density
        setColor(color)
        stroke?.let { setStroke((1 * density).toInt(), it) }
    }

    private fun GradientDrawable.withRipple() =
        android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(Color.argb(40, 0, 0, 0)), this, null)

    companion object {
        val INK_LIGHT = Color.parseColor("#FFF7EE")
        val INK_DARK = Color.parseColor("#2B1A26")
        val CREAM = Color.parseColor("#FFF3E6")
        val READY = Color.parseColor("#9BE3A8")
        fun withAlpha(color: Int, a: Float) = (color and 0x00FFFFFF) or ((a * 255).toInt() shl 24)
    }
}
