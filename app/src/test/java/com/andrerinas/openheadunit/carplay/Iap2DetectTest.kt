package com.andrerinas.openheadunit.carplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The marker logic decides whether wireless CarPlay may start: DiPlay dies unless the first six bytes
 * it reads are the iAP2 marker, and the module route hands the link over only once the marker reply
 * is at the front of the queue. Bytes come from Bluetooth in pieces of any size, so every case here is
 * also fed in pieces.
 */
class Iap2DetectTest {

    private fun bytes(hex: String): ByteArray =
        hex.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.map { it.toInt(16).toByte() }.toByteArray()

    private val marker = "ff 55 02 00 ee 10"

    // ---------------------------------------------------------------------------------------------
    // The marker
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `the marker is the six iAP2 detect bytes`() {
        assertEquals(marker, Iap2Detect.hex(Iap2Detect.MARKER))
    }

    @Test
    fun `startsWithMarker needs all six bytes at the front`() {
        assertTrue(Iap2Detect.startsWithMarker(bytes("$marker ff 5a 00")))
        assertTrue(Iap2Detect.startsWithMarker(bytes(marker)))
        assertFalse(Iap2Detect.startsWithMarker(bytes("ff 55 02 00 ee")))
        assertFalse(Iap2Detect.startsWithMarker(bytes("00 $marker")))
        assertFalse(Iap2Detect.startsWithMarker(bytes("ff 55 02 00 ee 11")))
        assertFalse(Iap2Detect.startsWithMarker(ByteArray(0)))
    }

    @Test
    fun `a reply in one piece is found at once`() {
        val s = Iap2Detect.Scanner()
        s.feed(bytes(marker))
        assertEquals(Iap2Detect.Start.MARKER, s.start())
        assertEquals(0, s.markerAt())
        assertEquals(0, s.junk())
    }

    @Test
    fun `a reply split over two reads is a prefix first and the marker after`() {
        val s = Iap2Detect.Scanner()
        s.feed(bytes("ff 55 02"))
        assertEquals(Iap2Detect.Start.PREFIX, s.start())
        assertEquals(-1, s.markerAt())
        assertEquals("all three bytes may still be the marker", 0, s.junk())
        s.feed(bytes("00 ee 10"))
        assertEquals(Iap2Detect.Start.MARKER, s.start())
        assertEquals(0, s.markerAt())
    }

    @Test
    fun `a reply fed one byte at a time is found on its sixth byte`() {
        val s = Iap2Detect.Scanner()
        val all = bytes(marker)
        for (i in all.indices) {
            assertEquals(-1, s.markerAt())
            s.feed(all, i, 1)
        }
        assertEquals(0, s.markerAt())
        assertEquals(6L, s.total)
    }

    @Test
    fun `the marker is found behind other bytes, and those bytes are junk`() {
        val s = Iap2Detect.Scanner()
        s.feed(bytes("00 11"))
        s.feed(bytes("$marker ff 5a"))
        assertEquals("DiPlay would refuse this stream as it began", Iap2Detect.Start.OTHER, s.start())
        assertEquals(2, s.markerAt())
        assertEquals(2, s.junk())
        s.discard(s.junk())
        assertEquals(0, s.markerAt())
        assertEquals(10L, s.total)
        assertEquals(8, s.heldCount)
    }

    @Test
    fun `junk keeps a tail that may still become the marker`() {
        val s = Iap2Detect.Scanner()
        s.feed(bytes("00 11 22 ff 55"))
        assertEquals(-1, s.markerAt())
        assertEquals("ff 55 may begin a marker", 3, s.junk())
        s.discard(s.junk())
        s.feed(bytes("02 00 ee 10"))
        assertEquals(0, s.markerAt())
    }

    @Test
    fun `a near miss is not the marker and is all junk`() {
        val s = Iap2Detect.Scanner()
        s.feed(bytes("ff 55 02 00 ee 11"))
        assertEquals(Iap2Detect.Start.OTHER, s.start())
        assertEquals(-1, s.markerAt())
        assertEquals(6, s.junk())
    }

    @Test
    fun `a doubled start byte still finds the marker one byte in`() {
        val s = Iap2Detect.Scanner()
        s.feed(bytes("ff ff 55 02 00 ee 10"))
        assertEquals(1, s.markerAt())
    }

    @Test
    fun `two echoes in a row put the first at the front`() {
        val s = Iap2Detect.Scanner()
        s.feed(bytes("$marker $marker"))
        assertEquals(0, s.markerAt())
        assertEquals(0, s.junk())
    }

    @Test
    fun `the first bytes are kept for the report whatever is discarded`() {
        val s = Iap2Detect.Scanner()
        assertNull(s.firstHex())
        assertEquals(Iap2Detect.Start.EMPTY, s.start())
        s.feed(bytes("00 01 02"))
        s.discard(3)
        s.feed(ByteArray(40) { 0x33 })
        val first = s.firstHex()!!
        assertTrue(first, first.startsWith("00 01 02 33"))
        assertEquals("32 bytes kept", 32, first.split(" ").size)
        assertEquals(43L, s.total)
    }

    // ---------------------------------------------------------------------------------------------
    // The module's address
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `the daemon's bare address becomes colon form`() {
        // InitInfo as captured on a real unit: local_mac_address="00025BD350BC".
        assertEquals("00:02:5B:D3:50:BC", Iap2Detect.normalizeMac("00025BD350BC"))
        assertEquals("00:02:5B:D3:50:BC", Iap2Detect.normalizeMac("00:02:5b:d3:50:bc"))
        assertEquals("00:02:5B:D3:50:BC", Iap2Detect.normalizeMac("00-02-5B-D3-50-BC"))
        assertEquals("00:02:5B:D3:50:BC", Iap2Detect.normalizeMac(" 00025bd350bc "))
    }

    @Test
    fun `placeholders and broken addresses are refused`() {
        assertNull(Iap2Detect.normalizeMac("000000000000"))
        assertNull(Iap2Detect.normalizeMac("00:00:00:00:00:00"))
        assertNull(Iap2Detect.normalizeMac("02:00:00:00:00:00"))
        assertNull(Iap2Detect.normalizeMac("FFFFFFFFFFFF"))
        assertNull(Iap2Detect.normalizeMac("00025BD350B"))
        assertNull(Iap2Detect.normalizeMac("00025BD350BCX"))
        assertNull(Iap2Detect.normalizeMac(""))
        assertNull(Iap2Detect.normalizeMac(null))
    }

    // ---------------------------------------------------------------------------------------------
    // What a probe means
    // ---------------------------------------------------------------------------------------------

    private fun greeted(type: Int, phone: ModulePhone? = null, connected: Boolean = phone != null,
                        echo: Boolean = false, first: String? = null, linkState: String? = null) =
        ModuleTypeResult(type, ModuleReach.GREETED, phoneConnected = connected, phone = phone, echo = echo,
            firstBytes = first, markersSent = 7, linkState = linkState)

    private val iphone = ModulePhone("Test iPhone", "A4C3F0112233", 2)

    @Test
    fun `this app's own Android Auto on the daemon is busy, without dialling`() {
        val o = ModuleProbeOutcome.classify(emptyList(), ownAndroidAuto = true)
        assertEquals(ModuleProbeOutcome.Kind.BUSY, o.kind)
        assertTrue(o.ownAndroidAuto)
    }

    @Test
    fun `a refused first connection means no service`() {
        val o = ModuleProbeOutcome.classify(listOf(ModuleTypeResult(1, ModuleReach.REFUSED, detail = "ConnectException")))
        assertEquals(ModuleProbeOutcome.Kind.NOT_LISTENING, o.kind)
    }

    @Test
    fun `no greeting means busy`() {
        val o = ModuleProbeOutcome.classify(listOf(ModuleTypeResult(1, ModuleReach.NO_GREETING)))
        assertEquals(ModuleProbeOutcome.Kind.BUSY, o.kind)
        assertFalse(o.ownAndroidAuto)
        assertFalse(o.ownCarPlay)
    }

    @Test
    fun `greeted without a phone in any mode is no phone`() {
        val o = ModuleProbeOutcome.classify(listOf(greeted(1), greeted(3), greeted(8)))
        assertEquals(ModuleProbeOutcome.Kind.NO_PHONE, o.kind)
    }

    @Test
    fun `a connected phone that never answers is no CarPlay, and names the phone`() {
        val o = ModuleProbeOutcome.classify(listOf(greeted(1, iphone), greeted(3, iphone), greeted(8, iphone)))
        assertEquals(ModuleProbeOutcome.Kind.NO_CARPLAY, o.kind)
        assertEquals("Test iPhone", o.phone?.label())
        assertTrue(o.technical(), o.technical().contains("phone_type=2"))
    }

    @Test
    fun `a PhoneLinkState alone is never CarPlay`() {
        val o = ModuleProbeOutcome.classify(listOf(greeted(1, iphone, linkState = "is_linked=1 link_type=1")))
        assertEquals(ModuleProbeOutcome.Kind.NO_CARPLAY, o.kind)
        assertTrue(o.technical(), o.technical().contains("PhoneLinkState is_linked=1 link_type=1"))
    }

    @Test
    fun `a marker reply in any mode is CarPlay, with that mode and the reply`() {
        val o = ModuleProbeOutcome.classify(listOf(greeted(1, iphone), greeted(3, iphone, echo = true, first = marker)))
        assertEquals(ModuleProbeOutcome.Kind.CARPLAY_OK, o.kind)
        assertEquals(3, o.enableType)
        assertEquals(marker, o.firstBytes)
        assertEquals("Test iPhone", o.phone?.label())
    }

    @Test
    fun `a phone known only by address is named by it`() {
        assertEquals("A4C3F0112233", ModulePhone(null, "A4C3F0112233", null).label())
        assertNull(ModulePhone(" ", "", null).label())
    }

    @Test
    fun `nothing tried is not a verdict about the module`() {
        assertEquals(ModuleProbeOutcome.Kind.BUSY, ModuleProbeOutcome.classify(emptyList()).kind)
    }

    @Test
    fun `summaries say what each mode got`() {
        assertEquals("mode 1: refused (ConnectException)",
            ModuleTypeResult(1, ModuleReach.REFUSED, detail = "ConnectException").summary())
        assertTrue(greeted(3).summary().startsWith("mode 3: no phone connected, 7 markers sent, no reply"))
        assertTrue(greeted(8, iphone, first = "00 01").summary().contains("reply not CarPlay [00 01]"))
    }

    // ---------------------------------------------------------------------------------------------
    // The journal
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `the journal keeps only the newest lines, each timestamped`() {
        val j = ModuleJournal(capacity = 3, clock = { 0L })
        j.begin("connect")
        repeat(4) { j.add("line $it") }
        val lines = j.snapshot()
        assertEquals(listOf("line 1", "line 2", "line 3"), lines.map { it.substringAfter(' ').substringAfter(' ') })
        assertTrue(lines[0], Regex("^\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d\\.\\d{3} line 1$").matches(lines[0]))
        j.clear()
        assertTrue(j.snapshot().isEmpty())
    }
}
