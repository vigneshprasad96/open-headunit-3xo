package com.andrerinas.openheadunit.carplay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** 2.6.3: TopWay's link broadcast with no address ("") is not a phone to remember or compare against. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = com.andrerinas.openheadunit.App::class,
    shadows = [com.andrerinas.openheadunit.main.ThemedHomeInflateTest.ShadowApp::class],
)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ModuleAddressTest {
    @Test fun emptyOrMissingIsNoAddress() {
        assertFalse(CarPlayWireless.isAddress(""))
        assertFalse(CarPlayWireless.isAddress(null))
        assertFalse(CarPlayWireless.isAddress("34:DA:A1"))
    }

    @Test fun bothSpellingsAreAddresses() {
        assertTrue(CarPlayWireless.isAddress("34:DA:A1:68:FE:DE"))
        assertTrue(CarPlayWireless.isAddress("34DAA168FEDE"))
    }
}
