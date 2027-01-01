package com.andrerinas.openheadunit.main.settings

import android.content.Context
import android.content.Intent
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.carplay.UnitSkins
import com.andrerinas.openheadunit.main.theme.UiTheme
import com.andrerinas.openheadunit.utils.AppLog

/**
 * The Themes tab of Head Unit Settings: the look of the home, Radio, More Apps, Sound and call
 * screens. One switch per look, only one on at a time; the choice saves at once and every screen
 * takes it the next time it comes to the front. Layouts, tile sizes and icons are the same in both.
 */
class ThemesSettingsSection(private val context: Context, private val refresh: () -> Unit) {

    fun items(): List<SettingItem> {
        val current = UiTheme.current(context)
        val items = mutableListOf<SettingItem>()
        items.add(SettingItem.CategoryHeader("themeLook", R.string.theme_category_look))
        // The default first.
        for (theme in UiTheme.values().sortedByDescending { it == UiTheme.NEBULA }) {
            items.add(SettingItem.ToggleSettingEntry(
                stableId = "theme_${theme.key}",
                nameResId = theme.label,
                descriptionResId = theme.summary,
                isChecked = theme == current,
                onCheckedChanged = { on ->
                    // Turning the current look off does nothing: one is always on.
                    if (on && theme != UiTheme.current(context)) {
                        AppLog.i("Settings: theme = ${theme.key}")
                        UiTheme.set(context, theme)
                    }
                    refresh()
                },
            ))
        }
        // The Neon home (Synthwave) draws over either background; the home redraws as soon as it changes.
        if (current == UiTheme.SYNTHWAVE) {
            items.add(SettingItem.CategoryHeader("themeNeonScene", R.string.theme_neon_scene_category))
            items.add(SettingItem.ToggleSettingEntry(
                stableId = "theme_neon_painted",
                nameResId = R.string.theme_neon_painted,
                descriptionResId = R.string.theme_neon_painted_summary,
                isChecked = UiTheme.neonPainted(context),
                onCheckedChanged = { on ->
                    AppLog.i("Settings: Neon background = ${if (on) "painted" else "photo"}")
                    UiTheme.setNeonPainted(context, on)
                    refresh()
                },
            ))
        }
        items.add(SettingItem.InfoBanner("themeInfo", R.string.theme_info))
        UnitSkins.Skin.values().filter { UnitSkins.isFor(context, it) }.forEach { addSkin(items, it) }
        return items
    }

    /** The switch for one of the car's own apps, a way to open that app, and what the last try led to. */
    private fun addSkin(items: MutableList<SettingItem>, skin: UnitSkins.Skin) {
        val busy = UnitSkins.working == skin
        items.add(SettingItem.CategoryHeader("skins", R.string.skin_category))
        items.add(SettingItem.ToggleSettingEntry(
            stableId = "skin_${skin.app}",
            nameResId = R.string.skin_radio,
            descriptionResId = if (busy) R.string.skin_working else R.string.skin_radio_summary,
            isChecked = UnitSkins.isOn(context, skin) != busy,
            isEnabled = UnitSkins.working == null,
            onCheckedChanged = { on ->
                UnitSkins.set(context, skin, on, refresh)
                refresh()
            },
        ))
        items.add(SettingItem.SettingEntry(
            stableId = "skin_open_${skin.app}",
            nameResId = R.string.skin_open_radio,
            value = context.getString(R.string.skin_open_radio_summary),
            onClick = {
                runCatching { context.startActivity(context.packageManager.getLaunchIntentForPackage(skin.app)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { AppLog.w("Settings: could not open ${skin.app}: ${it.message}") }
            },
        ))
        UnitSkins.lastResult(context, skin)?.takeUnless { busy }?.let { items.add(SettingItem.InfoBanner("skinResult_${skin.app}", R.string.skin_category, it)) }
    }
}
