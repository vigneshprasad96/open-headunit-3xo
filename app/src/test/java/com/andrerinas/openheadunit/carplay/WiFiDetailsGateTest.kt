package com.andrerinas.openheadunit.carplay

import com.shilapi.xcertplay.transport.HotspotNeighbors
import com.shilapi.xcertplay.transport.WiFiDetailsGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WiFiDetailsGateTest {
    private var now = 0L
    private fun gate(joined: Boolean) = WiFiDetailsGate({ joined }, 12_000L) { now }

    @Test fun sendsWhenThePhoneIsNotOnTheHotspot() {
        val gate = gate(false)
        assertFalse(gate.holdBack(false))
        now = 60_000
        assertFalse(gate.takeDue())
    }

    @Test fun sendsOnceLaterWhenCarPlayDoesNotStart() {
        val gate = gate(true)
        assertTrue(gate.holdBack(false))
        assertEquals(12_000L, gate.pollTimeout(300_000L))
        now = 11_999
        assertFalse(gate.takeDue())
        now = 12_000
        assertTrue(gate.takeDue())
        assertFalse(gate.takeDue())
        assertFalse(gate.holdBack(false))
    }

    @Test fun neverSendsWhenCarPlayStarts() {
        val gate = gate(true)
        assertTrue(gate.holdBack(false))
        gate.startSessionSent()
        assertTrue(gate.holdBack(true))
        now = 60_000
        assertFalse(gate.takeDue())
        assertEquals(300_000L, gate.pollTimeout(300_000L))
    }

    @Test fun readsTheNeighbourTable() {
        val head = "IP address       HW type     Flags       HW address            Mask     Device\n"
        val joined = head + "192.168.43.20    0x1         0x2         02:11:22:33:44:55     *        wlan0\n"
        val silent = head + "192.168.43.20    0x1         0x0         00:00:00:00:00:00     *        wlan0\n"
        assertTrue(HotspotNeighbors.hasNeighbor(joined, "wlan0"))
        assertFalse(HotspotNeighbors.hasNeighbor(joined, "eth0"))
        assertFalse(HotspotNeighbors.hasNeighbor(silent, "wlan0"))
        assertFalse(HotspotNeighbors.hasNeighbor(head, "wlan0"))
    }
}
