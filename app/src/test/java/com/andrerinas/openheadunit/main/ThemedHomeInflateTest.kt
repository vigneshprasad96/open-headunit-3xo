package com.andrerinas.openheadunit.main

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.main.bento.NeonDecor
import com.andrerinas.openheadunit.main.theme.UiTheme
import java.time.Duration
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadows.ShadowApplication
import org.robolectric.util.reflector.Direct
import org.robolectric.util.reflector.ForType
import org.robolectric.util.reflector.Reflector.reflector
import java.nio.file.Files

/**
 * The home layouts, inflated by the real Android 10 framework as on the 3XO's head unit (TopWay T3,
 * Android 10). Some rules are only enforced on a device, not by the build: a `<gradient>` angle must
 * be a multiple of 45 there (2.2.0's Neon home fell back to the classic one on the car for exactly
 * that), a radial gradient needs a radius, a ripple needs a colour. Such a layout fails here instead.
 *
 * The activity applies the app's theme and then a [com.andrerinas.openheadunit.main.theme.UiTheme]
 * overlay, in BaseActivity's order, so every `?attr` of the home resolves as it does in the car.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class, qualifiers = "w1280dp-h480dp-land-mdpi")
// The app ships Android's Conscrypt, whose classes shadow the desktop one Robolectric would install
// (UnsatisfiedLinkError: no conscrypt_jni). The homes use no TLS, and the app needs Conscrypt only
// below Android 5 (ConscryptInitializer.isNeededForTls12).
@ConscryptMode(ConscryptMode.Mode.OFF)
class ThemedHomeInflateTest {

    class Host : AppCompatActivity() {
        var overlay = 0

        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.AppTheme)
            super.onCreate(savedInstanceState)
            theme.applyStyle(overlay, true)
        }
    }

    @Test
    fun neonHome() {
        val home = inflate(R.style.UiTheme_Synthwave, R.layout.fragment_home_neon)
        NeonDecor.apply(home)
        draw(home)
    }

    @Test
    @Config(qualifiers = "w1280dp-h480dp-land-night-mdpi")
    fun neonHomeAtNight() {
        val home = inflate(R.style.UiTheme_Synthwave, R.layout.fragment_home_neon)
        NeonDecor.apply(home)
        draw(home)
    }

    @Test
    fun auroraHome() = draw(inflate(R.style.UiTheme_Aurora, R.layout.fragment_home_aurora))

    /** The fallback that works on the car today: if this fails, the test is wrong, not the layouts. */
    @Test
    fun classicHome() = draw(inflate(R.style.UiTheme_Synthwave, R.layout.fragment_home_bento))

    /** 2.6.3's full-page Now Playing, in every look the app has. */
    @Test
    fun nowPlayingPageInEveryTheme() {
        for (theme in listOf(R.style.UiTheme_Synthwave, R.style.UiTheme_Aurora, R.style.UiTheme_Glass, R.style.UiTheme_Horizon)) {
            draw(inflate(theme, R.layout.activity_bento_now_playing))
        }
    }

    /**
     * The whole home as the car runs it: HomeFragment in an activity, with the real App and the look
     * chosen in settings. HomeFragment builds, binds and decorates the themed home itself and falls
     * back to the classic one (with a red bar saying why) on any failure there, so this checks the
     * themed home is the one still showing after a few seconds of running (clock ticks, card painting),
     * and then takes the activity down (pause, stop, destroy view), as leaving the home does.
     */
    @Test
    @Config(application = App::class, shadows = [ShadowApp::class])
    fun neonHomeRunsInHomeFragment() = runHome(UiTheme.SYNTHWAVE, R.id.neon_cp_title)

    @Test
    @Config(application = App::class, shadows = [ShadowApp::class])
    fun auroraHomeRunsInHomeFragment() = runHome(UiTheme.AURORA, R.id.bento_tile_sound)

    /**
     * The real App.onCreate, with the two things a device has and Robolectric lacks put in first: the
     * app's own DYNAMIC_RECEIVER_NOT_EXPORTED permission (Android grants it at install; androidx checks
     * it before every not-exported receiver below Android 13) and a native library folder (null here).
     */
    @Implements(App::class)
    class ShadowApp : ShadowApplication() {
        @RealObject
        lateinit var app: App

        @Implementation
        fun onCreate() {
            grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
            app.applicationInfo.nativeLibraryDir = Files.createTempDirectory("native-libs").toString()
            reflector(AppDirect::class.java, app).onCreate()
        }
    }

    @ForType(App::class)
    interface AppDirect {
        @Direct
        fun onCreate()
    }

    private fun runHome(look: UiTheme, marker: Int) {
        UiTheme.set(RuntimeEnvironment.getApplication(), look)
        val controller = Robolectric.buildActivity(Host::class.java)
        controller.get().overlay = look.overlay
        val activity = controller.setup().get()
        val home = HomeFragment()
        activity.supportFragmentManager.beginTransaction().add(android.R.id.content, home).commitNow()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        val view = home.requireView()
        val bar = texts(view).firstOrNull { it.contains("Please send a photo of this bar") }
        assertNull("The ${look.name} home fell back or lost its look: $bar", bar)
        assertNotNull("The ${look.name} home is not the one showing", view.findViewById<View>(marker))
        draw(view)
        controller.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun texts(view: View): List<String> = when (view) {
        is TextView -> listOf(view.text.toString())
        is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun inflate(overlay: Int, layout: Int): FrameLayout {
        val controller = Robolectric.buildActivity(Host::class.java)
        controller.get().overlay = overlay
        val activity = controller.create().get()
        val container = FrameLayout(activity)
        LayoutInflater.from(activity).inflate(layout, container, true)
        return container
    }

    /** One frame at the unit's size, so the drawables' own drawing code runs as well. */
    private fun draw(view: View) {
        val width = 1280
        val height = 480
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, width, height)
        view.draw(Canvas(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)))
    }
}
