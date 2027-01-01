package com.andrerinas.openheadunit.main

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.PackageInfo
import android.graphics.Color
import android.view.View
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.carplay.ConnectingScreen
import com.andrerinas.openheadunit.connection.carkey.topway.TopwayRadio
import com.andrerinas.openheadunit.connection.carkey.topway.TopwaySound
import com.andrerinas.openheadunit.connection.carkey.topway.TopwayWheel
import com.andrerinas.openheadunit.main.NebulaPreviewTest.Companion.checkTargets
import com.andrerinas.openheadunit.main.NebulaPreviewTest.Companion.cover
import com.andrerinas.openheadunit.main.NebulaPreviewTest.Companion.idle
import com.andrerinas.openheadunit.main.NebulaPreviewTest.Companion.picture
import com.andrerinas.openheadunit.main.NebulaPreviewTest.Companion.settle
import com.andrerinas.openheadunit.main.NebulaPreviewTest.Companion.text
import com.andrerinas.openheadunit.main.NebulaPreviewTest.Companion.words
import com.andrerinas.openheadunit.main.bento.BentoBluetoothActivity
import com.andrerinas.openheadunit.main.bento.BentoRadioActivity
import com.andrerinas.openheadunit.main.bento.MoreAppsActivity
import com.andrerinas.openheadunit.main.bento.NowPlayingActivity
import com.andrerinas.openheadunit.main.bento.SoundActivity
import com.andrerinas.openheadunit.main.horizon.HorizonLook
import com.andrerinas.openheadunit.main.nebula.NebulaRootView
import com.andrerinas.openheadunit.main.theme.UiTheme
import com.shilapi.xcertplay.CarPlaySettings
import com.shilapi.xcertplay.OpenHeadunitBridge
import com.shilapi.xcertplay.orchestration.CarPlayStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

/** Nebula's inner screens, built by their real activities, day and dusk, with the car's answers staged. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = App::class,
    shadows = [ThemedHomeInflateTest.ShadowApp::class],
    qualifiers = "w1280dp-h480dp-land-mdpi",
)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NebulaScreensPreviewTest {

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private var tuner: TopwayRadio? = null

    @Before
    fun nebula() {
        UiTheme.set(app, UiTheme.NEBULA)
        CarPlaySettings.setWireless(app, true)
        CarPlaySettings.setIphone(app, "00:11:22:33:44:55", "@vp")
        CarPlaySettings.setHotspot(app, "3XO", "test-password")
        for (name in listOf("com.tw.bt", "com.tw.radio")) shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = name })
    }

    @After
    fun reset() {
        HorizonLook.forceNight = null
        bluetooth(false)
        // The tuner and the sound chip are one object for the whole process: leave them as they were.
        tuner?.apply { set("source", -1); set("frequency", 0); set("stationName", ""); set("radioText", ""); get<IntArray>("presetFreq").fill(0) }
    }

    @Test
    fun apps() = both(MoreAppsActivity::class.java, "apps") { assertEquals("Apps", text(it.content(), R.id.sw_header_title)) }

    @Test
    fun radio() {
        both(BentoRadioActivity::class.java, "radio") { activity ->
            val radio: TopwayRadio = activity.get("radio")
            tuner = radio
            radio.set("error", null); radio.set("band", TopwayRadio.BAND_FM1); radio.set("frequency", 9830)
            radio.set("source", TopwayRadio.SOURCE_RADIO); radio.set("stationName", "Radio Mirchi"); radio.set("radioText", "Aaya Sher, from The Paradise")
            val saved: IntArray = radio.get("presetFreq")
            intArrayOf(9110, 9270, 9350, 9430, 9830, 0).forEachIndexed { i, f -> saved[i] = f }
            activity.call("render")
            assertEquals("98.3", text(activity.content(), R.id.radio_frequency).trimEnd('0'))
            if (HorizonLook.forceNight == true) return@both
            // The tuner silent: the screen says so and keeps its shape.
        }
        HorizonLook.forceNight = true
        open(BentoRadioActivity::class.java) { activity ->
            picture(activity.content(), "nebula-radio-unavailable-dusk")
            assertTrue(words(activity.content()).contains(app.getString(R.string.bento_radio_unavailable)))
        }
    }

    @Test
    fun nowPlaying() {
        both(NowPlayingActivity::class.java, "now-playing") { activity ->
            val v = activity.content()
            v.findViewById<TextView>(R.id.np_source).text = "CarPlay"
            v.findViewById<TextView>(R.id.np_title).text = "Aaya Sher (From “The Paradise”)"
            v.findViewById<TextView>(R.id.np_artist).text = "Anirudh Ravichander, Jangi Reddy"
            v.findViewById<TextView>(R.id.np_album).text = "The Paradise"
            v.findViewById<ImageView>(R.id.np_art).apply { visibility = View.VISIBLE; setImageBitmap(cover()) }
            v.findViewById<View>(R.id.np_progress_row).visibility = View.VISIBLE
            v.findViewById<ProgressBar>(R.id.np_progress).progress = 480
            v.findViewById<TextView>(R.id.np_elapsed).text = "1:48"
            v.findViewById<TextView>(R.id.np_remaining).text = "3:52"
            v.findViewById<View>(R.id.nb_np_hint).visibility = View.GONE
            v.findViewById<View>(R.id.np_open).visibility = View.VISIBLE
        }
        HorizonLook.forceNight = true
        open(NowPlayingActivity::class.java) { picture(it.content(), "nebula-now-playing-idle-dusk") }
    }

    @Test
    fun sound() {
        both(SoundActivity::class.java, "sound") { activity ->
            val sound: TopwaySound = activity.get("sound")
            sound.set("error", null)
            sound.set("chip", TopwaySound.Chip.NORMAL)
            activity.call("render")
        }
        HorizonLook.forceNight = false
        open(SoundActivity::class.java) { picture(it.content(), "nebula-sound-unavailable-day") }
    }

    @Test
    fun bluetooth() {
        both(BentoBluetoothActivity::class.java, "bluetooth", before = { bluetooth(true) }) { activity ->
            val v = activity.content()
            assertEquals(View.VISIBLE, v.findViewById<View>(R.id.nb_bt_chip).visibility)
            v.findViewById<TextView>(R.id.bt_music_title).text = "Aaya Sher (From “The Paradise”)"
            v.findViewById<TextView>(R.id.bt_music_artist).text = "Anirudh Ravichander, Jangi Reddy"
        }
        bluetooth(false)
        HorizonLook.forceNight = true
        open(BentoBluetoothActivity::class.java) { activity ->
            picture(activity.content(), "nebula-bluetooth-none-dusk")
            assertEquals(View.VISIBLE, activity.content().findViewById<View>(R.id.nb_bt_pair).visibility)
        }
    }

    @Test
    fun steering() {
        both(TopwayWheelActivity::class.java, "steering") { activity ->
            activity.call("setControlsEnabled", true)
            activity.set("learning", true)
            activity.get<MutableSet<Int>>("learned").addAll(TopwayWheel.FUNCTIONS.take(4).map { it.id })
            val asked = TopwayWheel.FUNCTIONS[4]
            activity.javaClass.getDeclaredMethod("onFunctionTapped", TopwayWheel.Function::class.java).apply { isAccessible = true }.invoke(activity, asked)
            activity.content().findViewById<RecyclerView>(R.id.topway_functions).adapter!!.notifyDataSetChanged()
        }
    }

    /** Every section of Settings, and the rail and search driving the same state as the plain look's tabs. */
    @Test
    fun settings() {
        for (night in listOf(true, false)) {
            val look = if (night) "dusk" else "day"
            HorizonLook.forceNight = night
            openSettings(SettingsActivity.SECTION_CARPLAY) { v ->
                assertNotNull("Settings fell back to the plain screen", v.findViewById<View>(R.id.nb_tab_carplay))
                picture(v, "nebula-settings-$look")
                checkTargets(v, "settings-$look")
                v.findViewById<View>(R.id.nb_tab_android_auto).performClick(); idle(1); settle(v)
                assertTrue(v.findViewById<View>(R.id.nb_tab_android_auto).isSelected)
                assertFalse(v.findViewById<View>(R.id.nb_tab_carplay).isSelected)
                picture(v, "nebula-settings-aa-$look")
                v.findViewById<View>(R.id.nb_tier_advanced).performClick(); idle(1); settle(v)
                assertTrue(v.findViewById<View>(R.id.nb_tier_advanced).isSelected)
                picture(v, "nebula-settings-advanced-$look")
                v.findViewById<View>(R.id.nb_tier_basic).performClick()
                v.findViewById<View>(R.id.nb_tab_themes).performClick(); idle(1); settle(v)
                picture(v, "nebula-settings-themes-$look")
                v.findViewById<RecyclerView>(R.id.settingsRecyclerView).apply { scrollToPosition(adapter!!.itemCount - 1) }
                idle(1); settle(v)
                picture(v, "nebula-settings-skin-$look")
                v.findViewById<TextView>(R.id.settingsSearch).text = "glass"; waitForRows(v) { it in 1..3 }
                v.findViewById<View>(R.id.nb_search_clear).performClick(); waitForRows(v) { it > 3 }
                assertEquals("", text(v, R.id.settingsSearch))
            }
        }
    }

    /** Every row kind of the list at once, drawn by Nebula's own rows. */
    @Test
    fun settingsRows() {
        for (night in listOf(true, false)) {
            HorizonLook.forceNight = night
            openSettings(null) { v ->
                val list = v.findViewById<RecyclerView>(R.id.settingsRecyclerView)
                val rows = com.andrerinas.openheadunit.main.settings.SettingsAdapter(nebula = true)
                list.adapter = rows
                fun entry(id: String) = com.andrerinas.openheadunit.main.settings.SettingItem.SettingEntry(id, R.string.theme_nebula, "Value", onClick = {})
                rows.submitList(listOf(
                    com.andrerinas.openheadunit.main.settings.SettingItem.SegmentedButtonSettingEntry("a", R.string.wireless_mode, listOf("Helper", "Native", "Server"), 1) {},
                    com.andrerinas.openheadunit.main.settings.SettingItem.SliderSettingEntry("b", R.string.sound_title, "40%", 40f, 0f, 100f, 1f) {},
                    com.andrerinas.openheadunit.main.settings.SettingItem.StreamSettingEntry("c", R.string.sound_title, "Media", R.string.theme_nebula_summary, null, {}, {}),
                    entry("d"),
                    com.andrerinas.openheadunit.main.settings.SettingItem.ActionButton("e", R.string.save) {},
                ))
                idle(1); settle(v)
                picture(v, "nebula-settings-rows-${if (night) "dusk" else "day"}")
            }
        }
    }

    /** The steps of a wireless connection, the stuck one amber with its remedy, and USB's plain words. */
    @Test
    fun connecting() {
        val activity = Robolectric.buildActivity(ThemedHomeInflateTest.Host::class.java).setup().get()
        var now = 1_000L
        var retries = 0
        fun screen(night: Boolean, wireless: Boolean = true): ConnectingScreen {
            HorizonLook.forceNight = night
            return ConnectingScreen(activity, object : OpenHeadunitBridge.WaitingActions {
                override fun retry() { retries++ }
                override fun resetWifi() = Unit
            }) { now }.also { it.info(OpenHeadunitBridge.WaitingInfo("Getting CarPlay ready…", "Keep the iPhone nearby, unlocked, with Bluetooth on.", wireless, false)) }
        }
        fun shot(view: View, name: String) { settle(view); picture(view, name); checkTargets(view, name) }
        for (night in listOf(true, false)) {
            val look = if (night) "dusk" else "day"
            shot(screen(night, wireless = false), "nebula-connecting-usb-$look")
            val s = screen(night)
            s.status(CarPlayStatus.DiscoveringMfi)
            s.status(CarPlayStatus.HotspotReady("3XO", "", 0, "", "192.168.43.1", ""))
            s.status(CarPlayStatus.RunningWireless)
            shot(s, "nebula-connecting-joining-$look")
            now += 125_000
            s.info(OpenHeadunitBridge.WaitingInfo("Getting CarPlay ready…", "", true, true))
            shot(s, "nebula-connecting-stuck-$look")
            assertTrue(words(s).contains(app.getString(R.string.connecting_try_again)))
            val refused = screen(night)
            refused.status(CarPlayStatus.DiscoveringMfi)
            refused.status(CarPlayStatus.HotspotReady("3XO", "", 0, "", "192.168.43.1", ""))
            refused.status(CarPlayStatus.RunningWireless)
            refused.get<com.andrerinas.openheadunit.carplay.ConnectingSteps>("steps").passwordRejected()
            refused.info(OpenHeadunitBridge.WaitingInfo("Getting CarPlay ready…", "", true, true))
            shot(refused, "nebula-connecting-refused-$look")
        }
        assertEquals(0, retries)
    }

    // --- Staging ---------------------------------------------------------------------------------

    private fun <A : Activity> both(type: Class<A>, name: String, before: () -> Unit = {}, stage: (A) -> Unit) {
        for (night in listOf(true, false)) {
            HorizonLook.forceNight = night
            before()
            open(type) { activity ->
                stage(activity)
                val look = if (night) "dusk" else "day"
                settle(activity.content())
                picture(activity.content(), "nebula-$name-$look")
                checkTargets(activity.content(), "$name-$look")
                assertEquals("$name is not in the $look colours", if (night) Color.parseColor("#101114") else Color.parseColor("#ECEEEF"), NebulaPreviewTest.pixel(activity.content()))
            }
        }
    }

    private fun <A : Activity> open(type: Class<A>, intent: Intent = Intent(app, type), then: (A) -> Unit) {
        val controller = Robolectric.buildActivity(type, intent).setup()
        idle(2)
        val content = controller.get().content()
        settle(content)
        assertTrue("${type.simpleName} fell back to the other look", firstChild(content) is NebulaRootView)
        then(controller.get())
        controller.pause().stop().destroy()
        idle(1)
    }

    /** The fragment in a plain activity, as the previews do for the home: SettingsActivity's own set-up needs a real device. */
    private fun openSettings(section: String?, then: (View) -> Unit) {
        val intent = Intent(app, ThemedHomeInflateTest.Host::class.java)
        section?.let { intent.putExtra(SettingsActivity.EXTRA_SECTION, it) }
        val controller = Robolectric.buildActivity(ThemedHomeInflateTest.Host::class.java, intent)
        controller.get().overlay = UiTheme.overlayFor(app)
        val activity = controller.setup().get()
        val settings = SettingsFragment()
        activity.supportFragmentManager.beginTransaction().add(android.R.id.content, settings).commitNow()
        idle(2)
        settle(settings.requireView())
        then(settings.requireView())
        controller.pause().stop().destroy()
        idle(1)
    }

    /** The list compares old and new rows on a thread of its own, which Robolectric's clock does not drive. */
    private fun waitForRows(view: View, expected: (Int) -> Boolean) {
        val list = view.findViewById<RecyclerView>(R.id.settingsRecyclerView)
        repeat(250) {
            idle(1); settle(view)
            if (expected(list.adapter!!.itemCount)) return
            Thread.sleep(20)
        }
        throw AssertionError("The list still has ${list.adapter!!.itemCount} rows")
    }

    private fun firstChild(view: View): View = (view as android.view.ViewGroup).getChildAt(0)
    private fun Activity.content(): View = findViewById(android.R.id.content)

    private fun bluetooth(on: Boolean) { App.provide(app).topwayCallBridge.set("moduleConnected", on) }

    private fun field(owner: Any, name: String) = generateSequence(owner.javaClass as Class<*>?) { it.superclass }
        .firstNotNullOf { c -> runCatching { c.getDeclaredField(name) }.getOrNull() }.apply { isAccessible = true }
    private fun Any.set(name: String, value: Any?) = field(this, name).set(this, value)
    @Suppress("UNCHECKED_CAST") private fun <T> Any.get(name: String): T = field(this, name).get(this) as T
    private fun Any.call(name: String, vararg args: Any) {
        javaClass.declaredMethods.first { it.name == name && it.parameterTypes.size == args.size }.apply { isAccessible = true }.invoke(this, *args)
    }
}
