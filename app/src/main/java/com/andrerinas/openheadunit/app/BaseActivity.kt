package com.andrerinas.openheadunit.app

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.main.horizon.HorizonLook
import com.andrerinas.openheadunit.main.theme.UiTheme
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.AppThemeManager
import com.andrerinas.openheadunit.utils.LocaleHelper
import com.andrerinas.openheadunit.utils.Settings
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import com.bumptech.glide.signature.ObjectKey
import java.io.File

/**
 * Base Activity that handles app language configuration, HUD mirroring, custom background, and live theme switching.
 * All activities should extend this class to properly apply the user's language preference and HUD mode.
 */
open class BaseActivity : AppCompatActivity() {

    private var currentLanguage: String? = null
    private var currentAppTheme: Settings.AppTheme? = null
    private var currentNightMode: Int = 0
    private var currentUseGradientBackground: Boolean = false
    private var currentUseExtremeDarkMode: Boolean = false
    private var currentHudMirroring: Boolean = false
    private var currentHomeBackgroundImagePath: String? = null
    private var currentUiTheme: UiTheme? = null

    /** When a screen follows the headlights between Nebula's day and dusk (it is built again in the other one). */
    protected enum class LookChange { NEVER, ON_RETURN, LIVE }

    /**
     * NEVER unless a screen says otherwise: building a projection, or Settings with unsaved changes, again
     * would end or lose it. They take the right one the next time they open.
     */
    protected open val lookChange: LookChange get() = LookChange.NEVER
    private var builtForNight: Boolean? = null
    private var lookWatcher: HorizonLook.Watcher? = null
    private var createdAt = 0L
    private val lookHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val followLook = Runnable { if (lookChanged() && !isFinishing) recreate() }

    private fun lookChanged(): Boolean = lookChange != LookChange.NEVER && builtForNight != null &&
        currentUiTheme == UiTheme.NEBULA && builtForNight != HorizonLook.night(this)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        createdAt = android.os.SystemClock.elapsedRealtime()
        super.onCreate(savedInstanceState)
        // The head-unit look (Synthwave or Glass), before any layout is inflated.
        currentUiTheme = UiTheme.applyTo(this)
        builtForNight = HorizonLook.night(this)
        val settings = Settings(this)
        currentLanguage = settings.appLanguage
        currentAppTheme = settings.appTheme
        currentNightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        currentUseGradientBackground = settings.useGradientBackground
        currentUseExtremeDarkMode = settings.useExtremeDarkMode
        currentHudMirroring = settings.hudMirroring
        currentHomeBackgroundImagePath = settings.homeBackgroundImagePath

        val appliedVersion = AppThemeManager.themeVersion.value
        AppThemeManager.themeVersion.observe(this) { version ->
            if (version != appliedVersion) {
                recreate()
            }
        }

        applyWindowBackground()
    }

    override fun setContentView(layoutResID: Int) {
        super.setContentView(layoutResID)
        applyHudMirroring()
    }

    /**
     * The screen in the current look: [nebula] with Nebula, [other] with the rest. Returns true for Nebula's. Its
     * layouts could not be tried on the unit before release, so one that fails to build gives way to the other.
     */
    protected fun setLookContentView(nebula: Int, other: Int): Boolean {
        if (currentUiTheme == UiTheme.NEBULA) {
            try {
                setContentView(nebula)
                return true
            } catch (e: Throwable) {
                AppLog.e("${javaClass.simpleName}: the Nebula screen could not be built, using the other one: $e | ${generateSequence(e.cause) { it.cause }.lastOrNull()}")
            }
        }
        setContentView(other)
        return false
    }

    override fun setContentView(view: View?) {
        super.setContentView(view)
        applyHudMirroring()
    }

    override fun setContentView(view: View?, params: ViewGroup.LayoutParams?) {
        super.setContentView(view, params)
        applyHudMirroring()
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        applyHudMirroring()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applyHudMirroring()
    }

    override fun onResume() {
        super.onResume()
        val settings = Settings(this)
        val actualNightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (currentLanguage != settings.appLanguage ||
            currentAppTheme != settings.appTheme ||
            currentNightMode != actualNightMode ||
            currentUseGradientBackground != settings.useGradientBackground ||
            currentUseExtremeDarkMode != settings.useExtremeDarkMode ||
            currentHudMirroring != settings.hudMirroring ||
            currentHomeBackgroundImagePath != settings.homeBackgroundImagePath ||
            currentUiTheme != UiTheme.current(this) || lookChanged()) {
            recreate()
        } else {
            applyHudMirroring()
            applyWindowBackground()
            applySystemBars()
            logScreen()
        }
    }

    /** 2.8.1: for the car's logs, which said nothing about the screens: what came up, in which look, how big, how fast. */
    private fun logScreen() {
        val since = createdAt
        createdAt = 0L
        window.decorView.post {
            val d = resources.displayMetrics
            AppLog.i("Screen: ${javaClass.simpleName} in front, look=$currentUiTheme ${if (builtForNight == true) "dusk" else "day"}, " +
                "${window.decorView.width}x${window.decorView.height} density=${d.density} font=${resources.configuration.fontScale} task=$taskId${if (isTaskRoot) " (first in it)" else ""}" +
                if (since > 0L) ", built in ${android.os.SystemClock.elapsedRealtime() - since} ms" else ", back again")
        }
    }

    override fun onStart() {
        super.onStart()
        if (lookChange != LookChange.LIVE || currentUiTheme != UiTheme.NEBULA) return
        // A short wait: a flicker of the headlights must not rebuild the screen twice.
        lookWatcher = HorizonLook.Watcher(this) {
            lookHandler.removeCallbacks(followLook)
            lookHandler.postDelayed(followLook, LOOK_SETTLE_MS)
        }.also { it.start() }
    }

    override fun onStop() {
        lookHandler.removeCallbacks(followLook)
        lookWatcher?.stop()
        lookWatcher = null
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // A dialog, a toast or the notification shade can bring the bars back; hide them again.
        if (hasFocus) applySystemBars()
    }

    /**
     * Every screen of the app follows the fullscreen setting (immersive by default), not only the
     * home and the projection, so the unit's top bar never shows inside the app.
     */
    protected fun applySystemBars() {
        com.andrerinas.openheadunit.utils.SystemUI.applySystemBars(window, Settings(this).fullscreenMode)
    }

    private companion object {
        const val LOOK_SETTLE_MS = 1_500L
    }

    /** How many opaque full-screen views (TvAmbientView) cover the window right now. */
    private var opaqueContentCount = 0

    /**
     * An opaque view covers the whole window: drop the window background under it, which would
     * otherwise be painted under every frame for nothing (a full-screen fill the GPU pays for).
     */
    fun setOpaqueContent(covered: Boolean) {
        opaqueContentCount = (opaqueContentCount + if (covered) 1 else -1).coerceAtLeast(0)
        applyWindowBackground()
    }

    protected fun applyHudMirroring() {
        val settings = Settings(this)
        findViewById<View>(android.R.id.content)?.scaleX = if (settings.hudMirroring) -1.0f else 1.0f
    }

    fun applyWindowBackground() {
        val settings = Settings(this)
        currentHomeBackgroundImagePath = settings.homeBackgroundImagePath
        if (opaqueContentCount > 0) {
            window.setBackgroundDrawable(null)
            return
        }
        val path = settings.homeBackgroundImagePath
        val file = if (path.isNotEmpty()) File(path) else null
        val isNightActive = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

        if (file != null && file.exists() && file.length() > 0) {
            // When dark mode is active and user wants OLED pure black at night:
            if (isNightActive && settings.homeBackgroundNightMode == Settings.BackgroundNightMode.PURE_BLACK) {
                window.setBackgroundDrawable(ColorDrawable(ContextCompat.getColor(this, R.color.extreme_dark_background)))
                return
            }

            try {
                Glide.with(this)
                    .asBitmap()
                    .load(file)
                    .signature(ObjectKey(file.lastModified()))
                    .centerCrop()
                    .into(object : CustomTarget<Bitmap>() {
                        override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
                            val isDestroyedCompat = Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && isDestroyed
                            if (!isFinishing && !isDestroyedCompat) {
                                val drawable = BitmapDrawable(resources, resource)
                                if (isNightActive && settings.homeBackgroundNightMode == Settings.BackgroundNightMode.DIM) {
                                    drawable.colorFilter = PorterDuffColorFilter(Color.argb(135, 0, 0, 0), PorterDuff.Mode.SRC_ATOP)
                                }
                                window.setBackgroundDrawable(drawable)
                            }
                        }

                        override fun onLoadCleared(placeholder: Drawable?) {}
                    })
            } catch (e: Exception) {
                AppLog.e("Failed to load custom background: ${e.message}")
                resetWindowBackgroundToTheme()
            }
        } else {
            resetWindowBackgroundToTheme()
        }
    }

    protected fun resetWindowBackgroundToTheme() {
        val settings = Settings(this)
        val isNightActive = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        if (settings.appTheme == Settings.AppTheme.EXTREME_DARK ||
            (isNightActive && (settings.useExtremeDarkMode || settings.homeBackgroundNightMode == Settings.BackgroundNightMode.PURE_BLACK))) {
            window.setBackgroundDrawable(ColorDrawable(ContextCompat.getColor(this, R.color.extreme_dark_background)))
        } else if (settings.useGradientBackground) {
            val drawable = ContextCompat.getDrawable(this, R.drawable.bg_gradient)?.mutate()
            if (isNightActive && settings.homeBackgroundNightMode == Settings.BackgroundNightMode.DIM) {
                drawable?.colorFilter = PorterDuffColorFilter(Color.argb(135, 0, 0, 0), PorterDuff.Mode.SRC_ATOP)
            }
            window.setBackgroundDrawable(drawable)
        } else {
            val drawable = ContextCompat.getDrawable(this, R.drawable.bg)?.mutate()
            if (isNightActive && settings.homeBackgroundNightMode == Settings.BackgroundNightMode.DIM) {
                drawable?.colorFilter = PorterDuffColorFilter(Color.argb(135, 0, 0, 0), PorterDuff.Mode.SRC_ATOP)
            }
            window.setBackgroundDrawable(drawable)
        }
    }
}
