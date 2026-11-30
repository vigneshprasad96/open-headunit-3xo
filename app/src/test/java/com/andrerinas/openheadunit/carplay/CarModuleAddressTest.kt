package com.andrerinas.openheadunit.carplay

import com.shilapi.xcertplay.OpenHeadunitFlags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The car module's Bluetooth address as wireless CarPlay publishes it (iAP2 identification and
 * AirPlay's bluetoothIDs need "AA:BB:CC:DD:EE:FF"; the vendor daemon writes it without colons).
 */
class CarModuleAddressTest {

    private fun canonical(raw: String?) = OpenHeadunitFlags.canonicalBluetoothAddress(raw)

    @Test
    fun daemonFormWithoutColonsGetsThem() {
        assertEquals("00:02:5B:D3:50:BC", canonical("00025BD350BC"))
    }

    @Test
    fun lowerCaseColonAndDashFormsAreUpperCased() {
        assertEquals("00:02:5B:D3:50:BC", canonical("00:02:5b:d3:50:bc"))
        assertEquals("00:02:5B:D3:50:BC", canonical("00-02-5B-D3-50-BC"))
        assertEquals("00:02:5B:D3:50:BC", canonical(" 00025bd350bc\n"))
    }

    @Test
    fun anythingButTwelveHexDigitsIsRejected() {
        assertNull(canonical(null))
        assertNull(canonical(""))
        assertNull(canonical("00025BD350B"))
        assertNull(canonical("00025BD350BC0"))
        assertNull(canonical("00025BD350BG"))
        assertNull(canonical("00:02:5B:D3:50"))
        assertNull(canonical("not an address"))
    }

    @Test
    fun placeholderAddressesAreRejected() {
        assertNull(canonical("000000000000"))
        assertNull(canonical("00:00:00:00:00:00"))
        assertNull(canonical("02:00:00:00:00:00"))
        assertNull(canonical("020000000000"))
        assertNull(canonical("ff:ff:ff:ff:ff:ff"))
    }
}
