package com.andrerinas.openheadunit.carplay

import com.shilapi.xcertplay.media.MediaCodecSupport
import com.shilapi.xcertplay.network.iwInfoChannel
import com.shilapi.xcertplay.network.iwSurveyChannel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** 2.5.2: the frame end marker (screen lag) and the hotspot channel read from the driver (iPhone join). */
class FrameEndAndHotspotChannelTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
    private val aud = bytes(0, 0, 0, 1, 0x09, 0xf0)
    private val slice = bytes(0, 0, 0, 1, 0x41, 0x9a, 0x22, 0x11)
    private val idr = bytes(0, 0, 0, 1, 0x65, 0x88, 0x84, 0x00, 0x33)

    @Test fun delimiterGoesAfterTheLastSlice() {
        assertArrayEquals(slice + aud, MediaCodecSupport.withFrameEndMarker(slice))
    }

    @Test fun leadingDelimitersAreMovedToTheEnd() {
        assertArrayEquals(slice + aud, MediaCodecSupport.withFrameEndMarker(aud + slice))
        assertArrayEquals(idr + aud, MediaCodecSupport.withFrameEndMarker(bytes(0, 0, 1, 0x09, 0x10) + aud + idr))
    }

    @Test fun nalUnitsInsideTheFrameAreKept() {
        val frame = bytes(0, 0, 0, 1, 0x06, 0x05, 0x01, 0x80) + idr + bytes(0, 0, 1, 0x01, 0x9a)
        assertArrayEquals(frame + aud, MediaCodecSupport.withFrameEndMarker(frame))
    }

    @Test fun aFrameOfOnlyDelimitersIsLeftAlone() {
        assertArrayEquals(aud, MediaCodecSupport.withFrameEndMarker(aud))
    }

    @Test fun markedFrameIsStillAKeyFrame() {
        val marked = MediaCodecSupport.withFrameEndMarker(aud + idr)
        assertEquals(true, MediaCodecSupport.isRandomAccess(marked, com.shilapi.xcertplay.airplay.VideoCodec.H264))
    }

    @Test fun iwInfoGivesTheChannel() {
        val text = """
            Interface wlan0
            	ifindex 9
            	addr 22:33:44:55:66:77
            	ssid m3xo
            	type AP
            	wiphy 0
            	channel 6 (2437 MHz), width: 20 MHz, center1: 2437 MHz
        """.trimIndent()
        assertEquals(6, iwInfoChannel(text))
        assertEquals(11, iwInfoChannel("type AP\n\tchannel 0 (2462 MHz)"))
        assertEquals(0, iwInfoChannel("Interface wlan0\n\ttype AP"))
    }

    @Test fun iwSurveyGivesTheChannelInUse() {
        val text = """
            Survey data from wlan0
            	frequency:			2412 MHz
            	noise:				-92 dBm
            Survey data from wlan0
            	frequency:			2437 MHz [in use]
            	noise:				-90 dBm
        """.trimIndent()
        assertEquals(6, iwSurveyChannel(text))
        assertEquals(0, iwSurveyChannel("Survey data from wlan0\n\tfrequency:\t\t\t2412 MHz"))
    }
}

class WifiConfigurationChannelTest {
    private fun frame(channel: Int) = com.shilapi.xcertplay.iap2.message.Iap2WirelessMessages
        .accessoryWiFiConfiguration("m3xo", "password1", channel, 2)

    @Test fun channelIsAlwaysSentEvenWhenUnknown() {
        // 2.6.0 left an unknown channel out and the iPhone stopped joining the hotspot; parameter 4 stays,
        // as 0 when unknown. It is 5 bytes on the wire: 2 length, 2 id, 1 value.
        assertEquals(frame(6).payload.size, frame(0).payload.size)
        assertEquals(6, frame(6).payload.last().toInt())
        assertEquals(0, frame(0).payload.last().toInt())
    }
}
