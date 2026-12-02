package com.andrerinas.openheadunit.carplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The module's address as gocsdk writes it on /dev/zj_bt_serial (lines seen in the car, 2026-12-02). */
class ZjSocketRouteTest {

    @Test
    fun addressFromTheBootBacklog() {
        val backlog = "\n\nDB005876CF7C61\n\n\nNAMahindra\n\nDT\n\nIS10005876CF7C61IE\n"
        assertEquals("00:58:76:CF:7C:61", ZjSocketRoute.parseAddress(backlog))
    }

    @Test
    fun addressFromTheCarPlayChannelLineAlone() {
        assertEquals("00:58:76:CF:7C:61", ZjSocketRoute.parseAddress("\r\nIS10005876CF7C61IE\r\n"))
    }

    @Test
    fun nothingUsefulGivesNull() {
        assertNull(ZjSocketRoute.parseAddress(""))
        assertNull(ZjSocketRoute.parseAddress("\nNAMahindra\nDT\n"))
        assertNull(ZjSocketRoute.parseAddress("DB000000000000\n"))
    }
}
