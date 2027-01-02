package com.andrerinas.openheadunit.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.8.1: events.log keeps the lines the car tests are read from. */
class DriveLogEventsTest {
    private val events = Regex(DriveLog.EVENTS)

    @Test fun theCarTestsLinesAreKept() {
        for (line in listOf(
            "airplay clock: in step with the iPhone after 412 ms",
            "airplay clock: no answer from the iPhone for 5010 ms",
            "Music on connect: finished after 2100 ms (playing=true radio=false presses=0)",
            "VpnControl: Stopping DummyVpnService (GitHub Build)",
            "CarPlay: Self Mode's dummy VPN is up; closing it, it blocks CarPlay's clock",
            "Screen: BentoRadioActivity in front, look=NEBULA dusk, 1280x480 density=1.0 font=1.0, built in 300 ms",
            "NebulaHome: large=CarPlay carplay=RUNNING androidAuto=false bluetoothPhone=true",
            "SoundActivity: the Nebula screen could not be built, using the other one: x",
            "HorizonLook: now dusk (headlight signal=true, screen dimmed=null)",
            "TopwayRadio: the car's sound source is 1 (was -1), radio playing=true",
            "TwUtilChannel[radio-source]: open on 0x301 with TWUtil(16)",
            "UnitSkins: com.tw.radio on: ON; the unit answered: Success",
            "Bluetooth: asked TopWay for its page 3",
            "I Choreographer: Skipped 45 frames!  The application may be doing too much work on its main thread.",
            "AapService: Android Auto search paused while CarPlay connects or runs",
            "AapService: Android Auto search goes on after 4021 s",
            "WifiJoinLog: link, a CarPlay attempt ended before the picture: signal=-71 dBm, tx retries=212",
            "Boot WakeLock released (TopWay closed the screens)",
            "AapService: onTaskRemoved — attempting restart",
        )) assertTrue(line, events.containsMatchIn(line))
    }

    @Test fun theSteadyStreamIsNot() {
        assertFalse(events.containsMatchIn("DiPlay-AudioStats: audio stats audioType=media channel=MEDIA rx=85 dropped=0"))
    }
}
