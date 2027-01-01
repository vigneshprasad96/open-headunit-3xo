package com.andrerinas.openheadunit.main

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.main.theme.UiTheme
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.time.Duration
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

/**
 * Pictures of the home screens as the head unit draws them (Android's own renderer, the app's fonts,
 * 1280x480 at mdpi), written to app/build/home-previews/. They show layout and drawing changes on the
 * PC before a build goes to the car; the unit's panel shows colours a little flatter than a laptop.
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
class HomePreviewTest {

    @Test
    fun neon() = shoot(UiTheme.SYNTHWAVE, "neon", alsoStaged = true)

    /** The Horizon home (design A) at dusk, headlights on. */
    @Test
    fun horizonDusk() {
        com.andrerinas.openheadunit.main.horizon.HorizonLook.forceNight = true
        try { shoot(UiTheme.HORIZON, "horizon-dusk", alsoStaged = true) } finally {
            com.andrerinas.openheadunit.main.horizon.HorizonLook.forceNight = null
        }
    }

    /** The Horizon home by day, headlights off. */
    @Test
    fun horizonDay() {
        com.andrerinas.openheadunit.main.horizon.HorizonLook.forceNight = false
        try { shoot(UiTheme.HORIZON, "horizon-day", alsoStaged = true) } finally {
            com.andrerinas.openheadunit.main.horizon.HorizonLook.forceNight = null
        }
    }

    /** The same home over the painted sunset (Themes > Synthwave home background > Painted sunset). */
    @Test
    fun neonPainted() {
        UiTheme.setNeonPainted(RuntimeEnvironment.getApplication(), true)
        shoot(UiTheme.SYNTHWAVE, "neon-painted", alsoStaged = true)
    }

    /**
     * A PC has no Bluetooth song, radio or Wi-Fi: the "-staged" picture puts the car's (a song over
     * Bluetooth, 97.2 FM, Bluetooth and Wi-Fi on) into the same views, to compare with the mockups.
     */
    private fun stage(view: View) {
        view.findViewById<TextView>(R.id.bento_music_title)?.text = "Aaya Sher (From “The Paradise”)"
        view.findViewById<TextView>(R.id.bento_music_artist)?.text = "Anirudh Ravichander, Jangi Reddy"
        view.findViewById<TextView>(R.id.bento_music_state)?.apply { text = "● BLUETOOTH"; visibility = View.VISIBLE }
        view.findViewById<View>(R.id.bento_music_controls)?.alpha = 1f
        view.findViewById<TextView>(R.id.bento_radio_freq)?.text = "97.2"
        view.findViewById<TextView>(R.id.bento_radio_unit)?.text = "MHz"
        view.findViewById<ImageView>(R.id.bento_status_bt)?.apply { setImageResource(R.drawable.sw_ic_bluetooth); visibility = View.VISIBLE }
        view.findViewById<ImageView>(R.id.bento_status_wifi)?.apply { setImageResource(R.drawable.sw_ic_wifi); visibility = View.VISIBLE }
    }

    /** The connecting screen (2.7.3) in the states a driver meets. */
    @Test
    fun connecting() {
        val app = RuntimeEnvironment.getApplication()
        com.shilapi.xcertplay.CarPlaySettings.setIphone(app, "00:11:22:33:44:55", "@vp")
        com.shilapi.xcertplay.CarPlaySettings.setHotspot(app, "3XO", "example-pass")
        val activity = Robolectric.buildActivity(ThemedHomeInflateTest.Host::class.java).setup().get()
        var now = 1_000L
        var retries = 0
        fun screen(night: Boolean): com.andrerinas.openheadunit.carplay.ConnectingScreen {
            com.andrerinas.openheadunit.main.horizon.HorizonLook.forceNight = night
            return com.andrerinas.openheadunit.carplay.ConnectingScreen(activity, object : com.shilapi.xcertplay.OpenHeadunitBridge.WaitingActions {
                override fun retry() { retries++ }
                override fun resetWifi() = Unit
            }) { now }.also { it.info(com.shilapi.xcertplay.OpenHeadunitBridge.WaitingInfo("Getting CarPlay ready…", "Keep the iPhone nearby.", true, false)) }
        }
        fun shot(screen: View, name: String) {
            screen.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
            screen.layout(0, 0, 1280, 480)
            picture(screen, name)
        }
        fun words(view: View): List<String> = when (view) {
            is TextView -> if (view.visibility == View.VISIBLE) listOf(view.text.toString()) else emptyList()
            is android.view.ViewGroup -> (0 until view.childCount).flatMap { words(view.getChildAt(it)) }
            else -> emptyList()
        }
        fun tap(view: View, text: String): Boolean = when {
            view is TextView && view.text.toString() == text -> view.performClick()
            view is android.view.ViewGroup -> (0 until view.childCount).any { tap(view.getChildAt(it), text) }
            else -> false
        }
        val ready = com.shilapi.xcertplay.orchestration.CarPlayStatus.HotspotReady("3XO", "", 0, "", "192.168.43.1", "")
        val failed = com.shilapi.xcertplay.orchestration.CarPlayStatus.Failed("x")
        try {
            val dusk = screen(night = true)
            shot(dusk, "connecting-0-before")
            dusk.status(com.shilapi.xcertplay.orchestration.CarPlayStatus.DiscoveringMfi)
            dusk.status(ready)
            dusk.status(com.shilapi.xcertplay.orchestration.CarPlayStatus.RunningWireless)
            shot(dusk, "connecting-1-joining")
            assertTrue(words(dusk).contains("Connecting to @vp") && !words(dusk).contains("Show password"))
            now += 125_000
            dusk.status(failed)
            shot(dusk, "connecting-2-not-joined-dusk")
            assertTrue(tap(dusk, "Show password"))
            shot(dusk, "connecting-3-password-shown")
            assertTrue(words(dusk).any { it.contains("example-pass") })
            assertTrue(tap(dusk, "Hide password"))
            assertTrue(words(dusk).none { it.contains("example-pass") })
            assertTrue(tap(dusk, "Try again") && retries == 1)
            val day = screen(night = false)
            day.status(ready)
            day.status(failed)
            shot(day, "connecting-4-no-iphone-day")
            day.status(com.shilapi.xcertplay.orchestration.CarPlayStatus.RunningWireless)
            now += 30_000
            day.info(com.shilapi.xcertplay.OpenHeadunitBridge.WaitingInfo("", null, true, false))
            shot(day, "connecting-5-not-joined-day")
        } finally {
            com.andrerinas.openheadunit.main.horizon.HorizonLook.forceNight = null
        }
    }

    @Test
    fun aurora() = shoot(UiTheme.AURORA, "aurora")

    /** The Synthwave backgrounds exactly as the unit paints them, for design mockups. */
    @Test
    fun scenes() {
        val resources = RuntimeEnvironment.getApplication().resources
        val dir = File("build/home-previews").absoluteFile.also { it.mkdirs() }
        writePng(com.andrerinas.openheadunit.main.synthwave.SynthwaveScene.get(resources, 1280, 480).sharp, File(dir, "scene-photo.png"))
        writePng(com.andrerinas.openheadunit.main.synthwave.SynthwaveScene.get(resources, 1280, 480, neon = true).sharp, File(dir, "scene-photo-night.png"))
    }

    private fun shoot(look: UiTheme, name: String, alsoStaged: Boolean = false) {
        val app = RuntimeEnvironment.getApplication()
        UiTheme.set(app, look)
        // As in the car: wireless CarPlay set up with the driver's iPhone chosen ("@vp ready").
        com.shilapi.xcertplay.CarPlaySettings.setWireless(app, true)
        com.shilapi.xcertplay.CarPlaySettings.setIphone(app, "00:11:22:33:44:55", "@vp")
        val controller = Robolectric.buildActivity(ThemedHomeInflateTest.Host::class.java)
        controller.get().overlay = look.overlay
        val activity = controller.setup().get()
        val home = HomeFragment()
        activity.supportFragmentManager.beginTransaction().add(android.R.id.content, home).commitNow()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        val view = home.requireView()
        if (look == UiTheme.SYNTHWAVE) assertAndroidAutoCentred(view)
        picture(view, name)
        if (alsoStaged) {
            stage(view)
            shadowOf(Looper.getMainLooper()).idle()
            picture(view, "$name-staged")
        }
        controller.pause().stop().destroy()
    }

    /**
     * 2.3.0 on the unit: the Android Auto pill's words sat at its top, with a gap under them. Real text
     * metrics only here (native graphics): the words' centre within 2 px of the pill's.
     */
    private fun assertAndroidAutoCentred(view: View) {
        fun top(v: View): Int = IntArray(2).also { v.getLocationInWindow(it) }[1]
        val pill = view.findViewById<View>(R.id.home_primary_card)
        val first = view.findViewById<View>(R.id.tv_aa_label)
        val last = view.findViewById<View>(R.id.aurora_aa_hint)
        val offset = (top(first) + top(last) + last.height) / 2f - (top(pill) + pill.height / 2f)
        println("Android Auto pill: ${pill.height} px tall, words ${top(first) - top(pill)} px from its top, " +
            "centre $offset px off")
        assertTrue("The Android Auto pill's words are $offset px off its centre", kotlin.math.abs(offset) <= 2f)
    }

    private fun picture(view: View, name: String) {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val out = File("build/home-previews/$name.png").absoluteFile
        out.parentFile.mkdirs()
        writePng(bitmap, out)
        println("Home preview: $out (${bitmap.width}x${bitmap.height})")
    }

    companion object {
        /** A plain RGBA PNG (unit tests compile against android.jar, so there is no ImageIO). */
        fun writePng(bitmap: Bitmap, out: File) {
            val w = bitmap.width
            val h = bitmap.height
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val raw = ByteArrayOutputStream(h * (1 + w * 4))
            for (y in 0 until h) {
                raw.write(0)
                for (x in 0 until w) {
                    val p = pixels[y * w + x]
                    raw.write(p shr 16 and 0xFF)
                    raw.write(p shr 8 and 0xFF)
                    raw.write(p and 0xFF)
                    raw.write(p ushr 24)
                }
            }
            val idat = ByteArrayOutputStream().also { DeflaterOutputStream(it).use { z -> z.write(raw.toByteArray()) } }.toByteArray()
            DataOutputStream(FileOutputStream(out)).use { png ->
                png.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
                fun chunk(type: String, data: ByteArray) {
                    val name = type.toByteArray(Charsets.US_ASCII)
                    png.writeInt(data.size)
                    png.write(name)
                    png.write(data)
                    png.writeInt(CRC32().apply { update(name); update(data) }.value.toInt())
                }
                chunk("IHDR", ByteBuffer.allocate(13).putInt(w).putInt(h).put(8).put(6).put(0).put(0).put(0).array())
                chunk("IDAT", idat)
                chunk("IEND", ByteArray(0))
            }
        }
    }
}
