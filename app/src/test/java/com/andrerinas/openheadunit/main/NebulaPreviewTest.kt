package com.andrerinas.openheadunit.main

import android.app.Application
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.carplay.CarPlaySession
import com.andrerinas.openheadunit.connection.CommManager
import com.andrerinas.openheadunit.main.horizon.HorizonLook
import com.andrerinas.openheadunit.main.nebula.NebulaHome
import com.andrerinas.openheadunit.main.nebula.NebulaTiles
import com.andrerinas.openheadunit.main.theme.UiTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/**
 * The Nebula look (2.8.0) as the head unit draws it, in every state, written to app/build/home-previews/
 * to compare with the approved mockups; and the limits of the design brief checked on the real views.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = App::class,
    shadows = [ThemedHomeInflateTest.ShadowApp::class],
    qualifiers = "w1280dp-h480dp-land-mdpi",
)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NebulaPreviewTest {

    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Before
    fun nebula() {
        UiTheme.set(app, UiTheme.NEBULA)
        com.shilapi.xcertplay.CarPlaySettings.setWireless(app, true)
        com.shilapi.xcertplay.CarPlaySettings.setIphone(app, "00:11:22:33:44:55", "@vp")
        shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = "com.tw.bt" })
    }

    @After
    fun reset() {
        HorizonLook.forceNight = null
        carPlay(false)
        androidAuto(false)
        bluetooth(false)
    }

    @Test
    fun homeIdle() = home(night = true, "nebula-home-idle-dusk") { view ->
        assertEquals("No phone", text(view, R.id.nb_phone_name))
        assertEquals(View.VISIBLE, view.findViewById<View>(R.id.nb_play_radio).visibility)
        assertFalse(view.findViewById<NebulaTiles>(R.id.nb_tiles).androidAutoLarge)
    }

    @Test
    fun homeIdleDay() = home(night = false, "nebula-home-idle-day")

    @Test
    fun homeCarPlay() = home(night = true, "nebula-home-dusk", before = { carPlay(true); bluetooth(true) }) { view ->
        song(view, "CarPlay", "Aaya Sher (From “The Paradise”)", "Anirudh Ravichander, Jangi Reddy", cover = true)
        assertEquals("Connected", largeStatus(view))
        assertEquals("@vp", text(view, R.id.nb_phone_name))
    }

    @Test
    fun homeBluetoothDay() = home(night = false, "nebula-home-day", before = { bluetooth(true) }) { view ->
        song(view, "Bluetooth", "Aaya Sher (From “The Paradise”)", "Anirudh Ravichander, Jangi Reddy", cover = false)
        assertEquals("Ready", largeStatus(view))
    }

    @Test
    fun homeLongTitle() = home(night = true, "nebula-home-long-title-dusk", before = { carPlay(true) }) { view ->
        song(view, "CarPlay", "Naa Ready (From “Leo”) [Tamil Original Motion Picture Soundtrack, Extended Mass Version]",
            "Anirudh Ravichander, Thalapathy Vijay, Asal Kolaar", cover = true)
    }

    /** Android Auto connected: it takes the large card and CarPlay keeps the small one. */
    @Test
    fun homeAndroidAuto() = home(night = true, "nebula-home-after-android-auto-dusk", before = { androidAuto(true) }) { view ->
        song(view, "Android Auto", "Aaya Sher (From “The Paradise”)", "Anirudh Ravichander, Jangi Reddy", cover = true)
        val tiles = view.findViewById<NebulaTiles>(R.id.nb_tiles)
        assertTrue(tiles.androidAutoLarge)
        val large = view.findViewById<View>(R.id.home_primary_card)
        val small = view.findViewById<View>(R.id.carplay_card)
        assertTrue("${large.width}x${large.height} beside ${small.width}x${small.height}", large.width > small.width && large.height > small.height)
        assertEquals("Connected", large.findViewById<View>(R.id.nb_large).findViewById<TextView>(R.id.nb_tile_status).text)
        assertTrue(small.isShown)
        settle(view)
        picture(view, "nebula-home-android-auto-dusk")
        checkTargets(view, "nebula-home-android-auto-dusk")
        // And back when it ends.
        androidAuto(false)
        settle(view)
        assertFalse(tiles.androidAutoLarge)
    }

    @Test
    fun largeTileRule() {
        assertFalse(NebulaHome.androidAutoLarge(androidAutoConnected = false, carPlayConnected = false))
        assertFalse(NebulaHome.androidAutoLarge(androidAutoConnected = false, carPlayConnected = true))
        assertTrue(NebulaHome.androidAutoLarge(androidAutoConnected = true, carPlayConnected = false))
        assertFalse(NebulaHome.androidAutoLarge(androidAutoConnected = true, carPlayConnected = true))
    }

    @Test
    fun homeMenu() {
        home(night = true, "nebula-menu-dusk") { it.findViewById<View>(R.id.bento_menu_button).performClick(); settle(it) }
        home(night = false, "nebula-menu-day") { it.findViewById<View>(R.id.bento_menu_button).performClick(); settle(it) }
    }

    @Test
    fun homeCall() = home(night = true, "nebula-call-dusk") { view ->
        view.findViewById<View>(R.id.bento_call_overlay).visibility = View.VISIBLE
        view.findViewById<TextView>(R.id.bento_call_state).text = "Incoming call"
        view.findViewById<TextView>(R.id.bento_call_name).text = "Karthik Sundaram"
        view.findViewById<TextView>(R.id.bento_call_number).text = "+91 98401 22419"
        view.findViewById<TextView>(R.id.bento_call_avatar).text = "K"
        view.findViewById<TextView>(R.id.bento_call_hangup_label).text = "Decline"
    }

    /** The headlights come on while the home is open: it is built again for dusk, and only once. */
    @Test
    fun homeFollowsTheHeadlights() {
        HorizonLook.forceNight = false
        val controller = Robolectric.buildActivity(ThemedHomeInflateTest.Host::class.java)
        controller.get().overlay = UiTheme.overlayFor(app)
        val activity = controller.setup().get()
        val home = HomeFragment()
        activity.supportFragmentManager.beginTransaction().add(android.R.id.content, home).commitNow()
        idle(3)
        fun page() = pixel(home.requireView())
        assertEquals(0xFFECEEEF.toInt(), page())
        HorizonLook.forceNight = true
        idle(65)
        assertEquals(0xFF101114.toInt(), page())
        controller.pause().stop().destroy()
    }

    // --- Staging ---------------------------------------------------------------------------------

    private fun home(night: Boolean, name: String, before: () -> Unit = {}, then: (View) -> Unit = {}) {
        HorizonLook.forceNight = night
        val controller = Robolectric.buildActivity(ThemedHomeInflateTest.Host::class.java)
        controller.get().overlay = UiTheme.overlayFor(app)
        val activity = controller.setup().get()
        before()
        val home = HomeFragment()
        activity.supportFragmentManager.beginTransaction().add(android.R.id.content, home).commitNow()
        idle(3)
        val view = home.requireView()
        assertTrue("The Nebula home fell back: " + words(view).filter { it.contains("photo of this bar") },
            words(view).none { it.contains("photo of this bar") })
        then(view)
        settle(view)
        picture(view, name)
        checkTargets(view, name)
        controller.pause().stop().destroy()
        idle(1)
    }

    /** A PC has no song: the same views with one in them. */
    private fun song(view: View, source: String, title: String, artist: String, cover: Boolean) {
        view.findViewById<TextView>(R.id.bento_clock).text = "8:15 PM"
        view.findViewById<View>(R.id.bento_music_chip).visibility = View.VISIBLE
        view.findViewById<TextView>(R.id.bento_music_source).text = source
        view.findViewById<TextView>(R.id.bento_music_title).text = title
        view.findViewById<TextView>(R.id.bento_music_artist).text = artist
        view.findViewById<View>(R.id.bento_music_controls).visibility = View.VISIBLE
        view.findViewById<View>(R.id.bento_music_controls).alpha = 1f
        view.findViewById<View>(R.id.nb_play_radio).visibility = View.GONE
        view.findViewById<View>(R.id.bento_tile_radio).findViewById<TextView>(R.id.nb_tile_status).text = "98.3 FM"
        if (!cover) return
        view.findViewById<ImageView>(R.id.bento_music_art).setImageBitmap(cover())
        view.findViewById<View>(R.id.bento_music_art_icon).visibility = View.GONE
        view.findViewById<View>(R.id.bento_music_progress_row).visibility = View.VISIBLE
        view.findViewById<ProgressBar>(R.id.bento_music_progress).progress = 480
        view.findViewById<TextView>(R.id.bento_music_elapsed).text = "1:48"
        view.findViewById<TextView>(R.id.bento_music_remaining).text = "3:52"
        view.findViewById<ImageView>(R.id.bento_music_play_icon).setImageResource(R.drawable.nb_ic_pause)
    }

    private fun carPlay(on: Boolean) = flow(CarPlaySession, CarPlaySession::class.java, "_active", on)

    private fun androidAuto(on: Boolean) = flow(App.provide(app).commManager, CommManager::class.java, "_connectionState",
        if (on) CommManager.ConnectionState.TransportStarted else CommManager.ConnectionState.Disconnected())

    private fun bluetooth(on: Boolean) {
        val bridge = App.provide(app).topwayCallBridge
        bridge.javaClass.getDeclaredField("moduleConnected").apply { isAccessible = true }.setBoolean(bridge, on)
    }

    @Suppress("UNCHECKED_CAST")
    private fun flow(owner: Any, type: Class<*>, field: String, value: Any) {
        (type.getDeclaredField(field).apply { isAccessible = true }.get(owner) as MutableStateFlow<Any>).value = value
    }

    companion object {
        fun idle(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

        /** Lays [view] out at the unit's size after a change. */
        fun settle(view: View) {
            idle(1)
            view.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 1280, 480)
        }

        fun text(view: View, id: Int) = view.findViewById<TextView>(id).text.toString()

        fun largeStatus(view: View) = view.findViewById<View>(R.id.carplay_card).findViewById<View>(R.id.nb_large)
            .findViewById<TextView>(R.id.nb_tile_status).text.toString()

        fun words(view: View): List<String> = when (view) {
            is TextView -> listOf(view.text.toString())
            is ViewGroup -> (0 until view.childCount).flatMap { words(view.getChildAt(it)) }
            else -> emptyList()
        }

        /** The brief's limit: every button on screen at least 64 px both ways (a list's own rows aside). */
        fun checkTargets(view: View, name: String) {
            val small = ArrayList<String>()
            fun walk(v: View) {
                if (v.visibility != View.VISIBLE) return
                if (v.isClickable && v.hasOnClickListeners() && v.width > 0 && (v.width < 64 || v.height < 64)) {
                    small += "${runCatching { v.resources.getResourceEntryName(v.id) }.getOrDefault(v.javaClass.simpleName)} ${v.width}x${v.height}"
                }
                if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            walk(view)
            assertTrue("$name has buttons under 64 px: $small", small.isEmpty())
        }

        fun pixel(view: View): Int = bitmap(view).getPixel(4, 4)

        private fun bitmap(view: View) = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }

        fun picture(view: View, name: String) {
            val out = File("build/home-previews/$name.png").absoluteFile
            out.parentFile.mkdirs()
            HomePreviewTest.writePng(bitmap(view), out)
        }

        /** A stand-in cover: a sun over hills, drawn here. */
        fun cover(): Bitmap {
            val b = Bitmap.createBitmap(352, 352, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            p.shader = android.graphics.LinearGradient(0f, 0f, 352f, 352f, intArrayOf(0xFF361B2A.toInt(), 0xFF9A3F38.toInt(), 0xFFEAA05A.toInt()), null, android.graphics.Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, 352f, 352f, p)
            p.shader = null
            p.color = 0xFFFCE5BE.toInt(); c.drawCircle(176f, 152f, 79f, p)
            p.color = 0xFF21141E.toInt(); c.drawRect(0f, 215f, 352f, 352f, p)
            p.color = 0xFF130B12.toInt(); c.drawRect(0f, 268f, 352f, 352f, p)
            return b
        }
    }
}
