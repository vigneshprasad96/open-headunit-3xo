package com.andrerinas.openheadunit.carplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class WifiLinkLineTest {
    private val dump = "Station 02:00:00:00:00:01 (on wlan0)\n\tinactive time:\t120 ms\n\trx bytes:\t1561\n\trx packets:\t7\n" +
        "\ttx packets:\t31\n\ttx retries:\t212\n\ttx failed:\t9\n\tsignal:  \t-71 dBm\n\ttx bitrate:\t6.5 MBit/s MCS 0\n"

    @Test fun oneLineWithoutTheAddress() {
        val line = WifiLinkLine.of(dump)
        assertEquals("inactive time=120 ms, rx packets=7, tx packets=31, tx retries=212, tx failed=9, signal=-71 dBm, " +
            "tx bitrate=6.5 MBit/s MCS 0", line)
        assertFalse(line.contains("02:00"))
    }

    @Test fun saysWhatIsMissing() {
        assertEquals("no phone on the hotspot", WifiLinkLine.of(""))
        assertEquals("not readable (local ADB not allowed?)", WifiLinkLine.of(null))
        assertEquals("command failed: No such device (-19)", WifiLinkLine.of("command failed: No such device (-19)\n"))
    }
}
