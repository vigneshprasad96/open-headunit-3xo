package com.andrerinas.openheadunit.carplay

import com.shilapi.xcertplay.airplay.NtpClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** 2.7.5: music is anchored on the iPhone's clock, so the start of music waits for it. */
class CarPlayClockTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val ntpEpoch = 2_208_988_800L

    /** An iPhone whose clock reads [uptime] seconds; [answers] false is the dummy VPN swallowing the packets. */
    private fun withPhone(uptime: Long, answers: Boolean, test: (NtpClock) -> Unit) =
        withPhone(uptime, AtomicBoolean(answers), test)

    private fun withPhone(uptime: Long, answers: AtomicBoolean, test: (NtpClock) -> Unit) {
        val phone = DatagramSocket(0, loopback)
        val began = System.nanoTime()
        thread(isDaemon = true) {
            runCatching {
                while (true) {
                    val packet = DatagramPacket(ByteArray(64), 64)
                    phone.receive(packet)
                    if (!answers.get()) continue
                    val ns = System.nanoTime() - began
                    val now = ((ntpEpoch + uptime + ns / 1_000_000_000L) shl 32) or
                        (((ns % 1_000_000_000L) shl 32) / 1_000_000_000L)
                    val reply = ByteBuffer.allocate(32)
                    reply.put(0, 0x80.toByte()).put(1, 211.toByte())
                    reply.putLong(8, ByteBuffer.wrap(packet.data).getLong(24)).putLong(16, now).putLong(24, now)
                    phone.send(DatagramPacket(reply.array(), 32, packet.socketAddress))
                }
            }
        }
        val clock = NtpClock()
        try {
            clock.listen()
            clock.start(loopback, phone.localPort)
            test(clock)
        } finally {
            clock.close()
            phone.close()
        }
    }

    private fun seconds(clock: NtpClock) = clock.syncedNtp().shiftRight(32).toLong() - ntpEpoch

    @Test fun theIphonesClockIsKnownBeforeMusicStarts() = withPhone(uptime = 35_000, answers = true) { clock ->
        assertTrue(clock.awaitSync(1_500))
        assertEquals(35_000.0, seconds(clock).toDouble(), 3.0)
    }

    @Test fun aSwallowedClockIsReportedAndDoesNotHang() = withPhone(uptime = 35_000, answers = false) { clock ->
        val began = System.nanoTime()
        assertFalse(clock.awaitSync(300))
        assertTrue((System.nanoTime() - began) / 1_000_000 < 2_000)
        assertTrue("still the unit's own date", seconds(clock) > 1_500_000_000L)
    }

    /** 2.8.1: the log says when the clock goes quiet and when it is back, each once. */
    @Test fun aSilentClockAndItsReturnAreLogged() {
        val answers = AtomicBoolean(false)
        withPhone(uptime = 35_000, answers = answers) { clock ->
            val events = LinkedBlockingQueue<String>()
            clock.onEvent = { events.add(it) }
            val silence = events.poll(9, TimeUnit.SECONDS)
            assertTrue("$silence", silence != null && silence.startsWith("no answer from the iPhone") && "none so far" in silence)
            answers.set(true)
            val back = events.poll(4, TimeUnit.SECONDS)
            assertTrue("$back", back != null && back.startsWith("the iPhone answers again"))
            assertTrue(clock.awaitSync(4_000))
        }
    }
}
