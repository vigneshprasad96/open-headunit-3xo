package com.andrerinas.openheadunit.main.settings

import com.andrerinas.openheadunit.carplay.CarPlaySession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** 2.6.0: the CarPlay tab shows only the everyday rows until "Show every CarPlay setting" is on. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = com.andrerinas.openheadunit.App::class,
    shadows = [com.andrerinas.openheadunit.main.ThemedHomeInflateTest.ShadowApp::class],
)
@ConscryptMode(ConscryptMode.Mode.OFF)
class CarPlaySettingsEssentialsTest {
    private val context = RuntimeEnvironment.getApplication()

    private fun ids() = CarPlaySettingsSection(context) {}.items().map { it.stableId }

    @Test fun everydayRowsOnlyByDefault() {
        CarPlaySession.setShowAllSettings(context, false)
        val ids = ids().filter { it != "cpNoIdentity" }
        assertEquals(listOf(
            "cpConnection", "cpwWireless",
            "cpPicture", "cpNightMode", "cpSize",
            "cpSound", "cpNavVolume", "cpMicBoost", "cpMicChannel", "cpWheelTracks", "cpEchoSuppression", "cpMusicStart", "cpFm",
            "cpTrouble", "cpCopyLogs", "cpRootCheck", "cpAppleTag", "cpConsole",
            "cpShowAll",
        ), ids)
    }

    @Test fun everythingWhenShowAllIsOn() {
        CarPlaySession.setShowAllSettings(context, true)
        val ids = ids()
        assertTrue(ids.toString(), ids.size > 25)
        assertTrue(ids.toString(), ids.containsAll(listOf("cpHevc", "cpMusicBuffer", "cpDropBluetooth", "cpwCheck", "cpReport", "cpShowAll")))
    }
}
