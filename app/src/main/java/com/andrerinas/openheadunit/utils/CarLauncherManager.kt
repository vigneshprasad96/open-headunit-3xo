package com.andrerinas.openheadunit.utils

import android.app.Activity
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings

object CarLauncherManager {

    private const val ALIAS_CLASS_NAME = "com.andrerinas.openheadunit.CarLauncherAlias"

    /**
     * Checks if the CarLauncherAlias component is currently enabled in PackageManager.
     */
    fun isLauncherEnabled(context: Context): Boolean {
        return try {
            val pm = context.packageManager ?: return false
            val component = ComponentName(context, ALIAS_CLASS_NAME)
            val state = pm.getComponentEnabledSetting(component)
            state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } catch (e: Exception) {
            AppLog.w("CarLauncherManager: failed to check launcher enabled state: ${e.message}")
            false
        }
    }

    /**
     * Enables or disables the CarLauncherAlias component.
     */
    fun setLauncherEnabled(context: Context, enabled: Boolean) {
        try {
            val pm = context.packageManager
            val component = ComponentName(context, ALIAS_CLASS_NAME)
            val newState = if (enabled) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
            pm.setComponentEnabledSetting(component, newState, PackageManager.DONT_KILL_APP)
            AppLog.i("CarLauncherManager: set launcher alias enabled=$enabled")
        } catch (e: Exception) {
            AppLog.e("CarLauncherManager: failed to set component enabled setting: ${e.message}")
        }
    }

    /**
     * Synchronizes the alias enabled state with the user's setting.
     * Useful on application startup.
     */
    fun syncWithSettings(context: Context, enabledSetting: Boolean) {
        val currentlyEnabled = isLauncherEnabled(context)
        if (currentlyEnabled != enabledSetting) {
            setLauncherEnabled(context, enabledSetting)
        }
    }

    /**
     * Checks whether Open Headunit is the unit's home app.
     *
     * From Android 10 the home app is a role, and the package manager answers this question with
     * this app's own alias as soon as the alias is enabled, which is not the same as the system
     * having picked it. The role manager is the one that knows, and the intent check stays for the
     * older units and for the ones where the role is not available.
     */
    fun isDefaultLauncher(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val roleManager = context.getSystemService(RoleManager::class.java)
                if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_HOME)) {
                    return roleManager.isRoleHeld(RoleManager.ROLE_HOME)
                }
            } catch (e: Exception) {
                AppLog.w("CarLauncherManager: RoleManager failed: ${e.message}, falling back to the intent check")
            }
        }
        return try {
            val pm = context.packageManager ?: return false
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val resolveInfo = pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            resolveInfo?.activityInfo?.packageName == context.packageName
        } catch (e: Exception) {
            AppLog.w("CarLauncherManager: failed to check default launcher: ${e.message}")
            false
        }
    }

    /**
     * Prompts the user to set Open Headunit as the default Home app.
     * Uses RoleManager on Android 10+ (API 29+), or ACTION_HOME_SETTINGS / Home intent on older APIs.
     */
    fun promptSetDefaultLauncher(context: Context) {
        if (!isLauncherEnabled(context)) {
            AppLog.w("CarLauncherManager: the home alias is off (Use as Car Launcher off?), so the system has nothing of ours to pick")
        }
        // Android 10+ (API 29+) RoleManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val roleManager = context.getSystemService(RoleManager::class.java)
                if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_HOME)) {
                    if (roleManager.isRoleHeld(RoleManager.ROLE_HOME)) {
                        AppLog.i("CarLauncherManager: OpenHU is already the default Home app (ROLE_HOME held)")
                        return
                    }
                    // The role dialog needs to know which app asks, and only startActivityForResult from
                    // an activity tells it: started with startActivity (+ NEW_TASK) it closes at once and
                    // nothing happens, which is what the 3XO's owner saw ("not able to make this the
                    // default launcher"). Without an activity, the settings pages below are next.
                    val activity = findActivity(context)
                    val intent = roleManager.createRequestRoleIntent(RoleManager.ROLE_HOME)
                    if (activity != null && intent.resolveActivity(context.packageManager) != null) {
                        activity.startActivityForResult(intent, REQUEST_HOME_ROLE)
                        AppLog.i("CarLauncherManager: asked for the Home role")
                        return
                    }
                }
            } catch (e: Exception) {
                AppLog.w("CarLauncherManager: RoleManager failed: ${e.message}, falling back to settings")
            }
        }

        // Fallback: the system's Home app setting, else its default apps page, else the Home chooser.
        for (action in listOf(Settings.ACTION_HOME_SETTINGS, "android.settings.MANAGE_DEFAULT_APPS_SETTINGS")) {
            val page = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (page.resolveActivity(context.packageManager) != null && runCatching { context.startActivity(page) }.isSuccess) {
                AppLog.i("CarLauncherManager: opened $action")
                return
            }
        }
        try {
            val chooserIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooserIntent)
        } catch (e2: Exception) {
            AppLog.e("CarLauncherManager: failed to prompt for default launcher: ${e2.message}")
        }
    }

    private const val REQUEST_HOME_ROLE = 0x4E01

    /** The activity behind [context] (a fragment's context is its activity, possibly wrapped). */
    private fun findActivity(context: Context): Activity? {
        var c: Context? = context
        while (c is ContextWrapper) {
            if (c is Activity) return c
            c = c.baseContext
        }
        return null
    }

    /**
     * Determines whether the main screen Exit button should be shown.
     * When Car Launcher mode is enabled or Open Headunit is acting as the system Home launcher,
     * the Exit button is hidden because exiting the Home launcher has no meaningful target.
     */
    fun shouldShowExitButton(isCarLauncherEnabled: Boolean, isDefaultLauncher: Boolean): Boolean {
        return !isCarLauncherEnabled && !isDefaultLauncher
    }
}
