package com.andrerinas.openheadunit.carplay

import android.content.Context
import com.shilapi.xcertplay.CarPlaySettings
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** 2.6.2: the car hotspot stays m3xo; 2.6.1's rename to m2xo is undone once. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = com.andrerinas.openheadunit.App::class,
    shadows = [com.andrerinas.openheadunit.main.ThemedHomeInflateTest.ShadowApp::class],
)
@ConscryptMode(ConscryptMode.Mode.OFF)
class HotspotNameKeptTest {
    private val context = RuntimeEnvironment.getApplication()

    private fun startFrom(version: Int, name: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY, version).commit()
        CarPlaySettings.setHotspot(context, name, "password123")
        CarPlayLauncher.applyCarDefaultsOnce(context, rightHandDrive = true)
    }

    @Test fun afterTwoSixOneTheNameGoesBackToM3xo() {
        startFrom(7, "m2xo")
        assertEquals("m3xo", CarPlaySettings.hotspotName(context))
        assertEquals("password123", CarPlaySettings.hotspotPassword(context))
    }

    @Test fun fromTwoSixZeroM3xoStays() {
        startFrom(6, "m3xo")
        assertEquals("m3xo", CarPlaySettings.hotspotName(context))
    }

    @Test fun aNameTheDriverTypedIsKept() {
        startFrom(7, "myhotspot")
        assertEquals("myhotspot", CarPlaySettings.hotspotName(context))
    }

    private companion object {
        const val PREFS = "carplay_launcher"
        const val KEY = "car_defaults_version"
    }
}
