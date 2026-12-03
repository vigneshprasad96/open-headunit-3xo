package com.andrerinas.openheadunit.main.theme

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.util.TypedValue
import android.view.ContextThemeWrapper
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import com.andrerinas.openheadunit.R

/**
 * The look of the head-unit screens (home, Radio, More Apps, Sound, the call card, the CarPlay
 * waiting screen). A theme fills in the `ui*` attributes of attrs_ui_theme.xml (colours, glass,
 * type) and picks the background scene; the screens share their layouts, except that Aurora (the
 * default) arranges the home in fragment_home_aurora, with the same cards and ids.
 *
 * Every BaseActivity applies the chosen one before it inflates anything, and recreates itself when
 * the choice changed while it was in the background.
 */
enum class UiTheme(val key: String, val overlay: Int, val label: Int, val summary: Int) {
    AURORA("aurora", R.style.UiTheme_Aurora, R.string.theme_aurora, R.string.theme_aurora_summary),
    SYNTHWAVE("synthwave", R.style.UiTheme_Synthwave, R.string.theme_synthwave, R.string.theme_synthwave_summary),
    GLASS("glass", R.style.UiTheme_Glass, R.string.theme_glass, R.string.theme_glass_summary),
    /** Design A (2026-12-03): the painted sunset fills the home; the other screens keep Synthwave's look. */
    HORIZON("horizon", R.style.UiTheme_Horizon, R.string.theme_horizon, R.string.theme_horizon_summary);

    companion object {
        private const val PREFS = "ui_theme"
        private const val KEY = "theme"
        private const val KEY_HORIZON_ONCE = "horizon_default_applied"

        @Volatile private var cached: UiTheme? = null
        private val listeners = LinkedHashSet<(UiTheme) -> Unit>()

        fun current(context: Context): UiTheme = cached ?: run {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            // Horizon once for everyone (the driver chose design A, 2026-12-03); a later choice is kept.
            if (!prefs.getBoolean(KEY_HORIZON_ONCE, false)) {
                prefs.edit().putString(KEY, HORIZON.key).putBoolean(KEY_HORIZON_ONCE, true).apply()
            }
            val key = prefs.getString(KEY, null)
            (values().firstOrNull { it.key == key } ?: HORIZON).also { cached = it }
        }

        /** Main thread. Saves [theme]; open screens pick it up when they next come to the front. */
        fun set(context: Context, theme: UiTheme) {
            if (current(context) == theme) return
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, theme.key).apply()
            cached = theme
            listeners.toList().forEach { it(theme) }
        }

        private const val KEY_NEON_SCENE = "neon_scene"

        /** The Neon home's background: the painted sunset (true) or the palm photo in night colours (false). */
        fun neonPainted(context: Context): Boolean =
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_NEON_SCENE, null) == "painted"

        fun setNeonPainted(context: Context, painted: Boolean) {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_NEON_SCENE, if (painted) "painted" else "photo").apply()
        }

        /** Runs [onChange] on the main thread when the Neon background is switched. Keep the result to stop it. */
        fun watchNeonScene(context: Context, onChange: () -> Unit): android.content.SharedPreferences.OnSharedPreferenceChangeListener {
            val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == KEY_NEON_SCENE) onChange()
            }
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).registerOnSharedPreferenceChangeListener(listener)
            return listener
        }

        fun unwatchNeonScene(context: Context, listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener) {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(listener)
        }

        fun addListener(listener: (UiTheme) -> Unit) { listeners.add(listener) }
        fun removeListener(listener: (UiTheme) -> Unit) { listeners.remove(listener) }

        /** Before setContentView. Returns the theme applied, to compare on resume. */
        fun applyTo(activity: Activity): UiTheme {
            val theme = current(activity)
            activity.theme.applyStyle(theme.overlay, true)
            return theme
        }

        /** [context] with the current look's attributes, whether or not its activity applied them. */
        fun themed(context: Context): Context {
            val probe = TypedValue()
            if (context.theme.resolveAttribute(R.attr.uiCardBg, probe, true)) return context
            return ContextThemeWrapper(context, current(context).overlay)
        }

        fun color(context: Context, attr: Int): Int {
            val c = themed(context)
            val value = TypedValue()
            c.theme.resolveAttribute(attr, value, true)
            return if (value.resourceId != 0) ContextCompat.getColor(c, value.resourceId) else value.data
        }

        fun resource(context: Context, attr: Int): Int {
            val value = TypedValue()
            themed(context).theme.resolveAttribute(attr, value, true)
            return value.resourceId
        }

        fun drawable(context: Context, attr: Int): Drawable? {
            val c = themed(context)
            return resource(c, attr).takeIf { it != 0 }?.let { ContextCompat.getDrawable(c, it) }
        }

        fun font(context: Context, attr: Int): Typeface? =
            resource(context, attr).takeIf { it != 0 }?.let { runCatching { ResourcesCompat.getFont(context, it) }.getOrNull() }

        fun caps(context: Context): Boolean {
            val value = TypedValue()
            themed(context).theme.resolveAttribute(R.attr.uiCaps, value, true)
            return value.data != 0
        }

        /** A clean look (Glass, or Aurora built on it): no neon grids or condensed capitals in shared widgets. */
        fun isGlass(context: Context): Boolean = current(context) == GLASS || current(context) == AURORA

        /** Aurora has its own home layout (fragment_home_aurora) and background scene. */
        fun isAurora(context: Context): Boolean = current(context) == AURORA
    }
}
