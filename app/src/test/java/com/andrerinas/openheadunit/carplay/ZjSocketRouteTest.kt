package com.andrerinas.openheadunit.carplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The module's address as gocsdk writes it on /dev/zj_bt_serial (lines seen in the car, 2026-12-02). */
class ZjSocketRouteTest {

    @Test
    fun addressFromTheBootBacklog() {
        val backlog = "\n\nDB001122AABBCC\n\n\nNAMahindra\n\nDT\n\nIS10001122AABBCCIE\n"
        assertEquals("00:11:22:AA:BB:CC", ZjSocketRoute.parseAddress(backlog))
    }

    @Test
    fun addressFromTheCarPlayChannelLineAlone() {
        assertEquals("00:11:22:AA:BB:CC", ZjSocketRoute.parseAddress("\r\nIS10001122AABBCCIE\r\n"))
    }

    @Test
    fun nothingUsefulGivesNull() {
        assertNull(ZjSocketRoute.parseAddress(""))
        assertNull(ZjSocketRoute.parseAddress("\nNAMahindra\nDT\n"))
        assertNull(ZjSocketRoute.parseAddress("DB000000000000\n"))
    }
}
