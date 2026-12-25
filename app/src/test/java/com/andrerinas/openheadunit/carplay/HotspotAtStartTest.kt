package com.andrerinas.openheadunit.carplay

import com.shilapi.xcertplay.OpenHeadunitBridge
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** 2.6.4: the car hotspot is switched on at start only when wireless CarPlay on it asks for that. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = com.andrerinas.openheadunit.App::class,
    shadows = [com.andrerinas.openheadunit.main.ThemedHomeInflateTest.ShadowApp::class],
)
@ConscryptMode(ConscryptMode.Mode.OFF)
class HotspotAtStartTest {
    @Test fun nothingHappensWithoutTheCarHotspotSetting() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("diplay_car_hotspot", 0).edit().putBoolean("auto_enable", false).commit()
        assertNull(OpenHeadunitBridge.switchOnCarHotspot(context, 1_000) {})
    }
}
