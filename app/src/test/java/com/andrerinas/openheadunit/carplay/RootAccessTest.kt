package com.andrerinas.openheadunit.carplay

import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** 2.6.5: the root check stops at "turn on USB debugging", and hostapd's channel is read right. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = com.andrerinas.openheadunit.App::class,
    shadows = [com.andrerinas.openheadunit.main.ThemedHomeInflateTest.ShadowApp::class],
)
@ConscryptMode(ConscryptMode.Mode.OFF)
class RootAccessTest {
    @Test fun withUsbDebuggingOffAndNoShellItAsksForItAndSavesNothing() {
        // On the test machine there is no /system/bin/sh, so the flags cannot be set: nothing may be
        // saved as the value to restore, and the driver is sent to Developer options instead.
        val context = RuntimeEnvironment.getApplication()
        Settings.Global.putInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0)
        assertTrue(RootAccess.check(context) is RootAccess.Check.NeedsUsbDebugging)
        assertEquals(false, RootAccess.rootWorked(context))
        assertEquals(false, RootAccess.debuggingFlagsSet(context))
    }

    @Test fun channelFromHostapdStatus() {
        assertEquals(6, RootAccess.channelFrom("state=ENABLED\nphy=phy0\nfreq=2437\nchannel=6\n"))
        assertEquals(11, RootAccess.channelFrom("state=ENABLED\nfreq=2462\n"))
        assertNull(RootAccess.channelFrom("FAIL\n"))
    }

    @Test fun channelFromAndroidsWifiReport() {
        assertEquals(6, RootAccess.channelFromWifiDump("SoftApManager: ...\n  mReportedFrequency: 2437\n  mReportedBandwidth: 1"))
        assertEquals(11, RootAccess.channelFromWifiDump("mSoftApInfo SoftApInfo{frequency=2462, bandwidth=2}"))
        assertEquals(1, RootAccess.channelFromWifiDump("mApConfig.apChannel: 0\nmReportedFrequency: 2412"))
        assertNull(RootAccess.channelFromWifiDump("mApConfig.apChannel: 0\nmApConfig.apBand: 0"))
        assertEquals(3, RootAccess.channelFromWifiDump("mApConfig.apChannel: 3"))
    }

    @Test fun appleTagIsDiPlaysElement() {
        // Element 221 (dd), 8 bytes, then DiPlay's payload 00a0400000020021.
        assertEquals("dd08" + "00a0400000020021", RootAccess.APPLE_TAG)
    }
}
