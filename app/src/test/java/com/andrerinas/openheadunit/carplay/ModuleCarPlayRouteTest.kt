package com.andrerinas.openheadunit.carplay

import android.os.SystemClock
import com.andrerinas.openheadunit.connection.wifi.modes.nativeaa.zbt.ZbtDaemonReachability
import com.andrerinas.openheadunit.connection.wifi.modes.nativeaa.zbt.ZbtFraming
import com.andrerinas.openheadunit.connection.wifi.modes.nativeaa.zbt.ZbtMessages
import com.andrerinas.openheadunit.utils.AppLog
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.mockito.MockedStatic
import org.mockito.Mockito.mockStatic
import java.io.Closeable
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * The module route against a scripted daemon on a local socket: the same framing as `gocsdk_zj`, the
 * greeting it sends to the client it serves, and an "iPhone" that answers the iAP2 marker only for
 * the mode the test picks. Real time, real sockets; each test takes a few seconds at most.
 */
class ModuleCarPlayRouteTest {

    private lateinit var clock: MockedStatic<SystemClock>
    private var savedLogger: AppLog.Logger? = null
    private val daemons = ArrayList<FakeDaemon>()

    @Before
    fun setUp() {
        clock = mockStatic(SystemClock::class.java)
        clock.`when`<Long> { SystemClock.elapsedRealtime() }.thenAnswer { System.nanoTime() / 1_000_000L }
        savedLogger = AppLog.LOGGER
        AppLog.LOGGER = object : AppLog.Logger {
            override fun println(priority: Int, tag: String, msg: String) = Unit
        }
        ModuleCarPlayRoute.resetForTest()
    }

    @After
    fun tearDown() {
        daemons.forEach { it.close() }
        ModuleCarPlayRoute.resetForTest()
        ZbtDaemonReachability.setCarrierLive(false)
        ZbtDaemonReachability.setCarrierWantsClient(false)
        savedLogger?.let { AppLog.LOGGER = it }
        clock.close()
    }

    private fun daemon(
        greet: Boolean = true,
        echoType: Int? = 1,
        junkBeforeEcho: ByteArray = ByteArray(0),
        splitEcho: Boolean = false,
        phone: ByteArray? = null,
    ) = FakeDaemon(greet, echoType, junkBeforeEcho, splitEcho, phone).also { daemons += it }

    private fun freePort(): Int = ServerSocket(0, 1, InetAddress.getByName(HOST)).use { it.localPort }

    private fun readFully(link: com.shilapi.xcertplay.OpenHeadunitFlags.ModuleLink, count: Int): ByteArray {
        val out = ByteArray(count)
        var have = 0
        while (have < count) {
            val n = link.input.read(out, have, count - have)
            if (n < 0) fail("link ended after $have bytes")
            have += n
        }
        return out
    }

    // ---------------------------------------------------------------------------------------------
    // connect
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `the iPhone's marker answer links, and CarPlay reads that answer first`() {
        val d = daemon(echoType = 1, splitEcho = true)
        val link = ModuleCarPlayRoute.connectTo(HOST, d.port, 9_000, { false }, {})
        try {
            assertArrayEquals(Iap2Detect.MARKER, readFully(link, 6))
            // One RequestInit and one RequestReconn for the mode, then markers.
            assertEquals(listOf(1), d.initTypes())
            assertEquals(listOf(1), d.reconnTypes())
            assertTrue(d.markers() >= 1)
            // What CarPlay writes goes out as one 0x105 frame.
            val syn = byteArrayOf(0xFF.toByte(), 0x5A, 0x00, 0x1A)
            link.output.write(syn)
            link.output.flush()
            d.awaitFrame { id, body -> id == ZbtMessages.RFCOMM_DATA && body.contentEquals(syn) }
            assertEquals("00:02:5B:D3:50:BC", ModuleCarPlayRoute.knownAddress())
            assertNull(ModuleCarPlayRoute.lastFailure)
            val journal = ModuleCarPlayRoute.journalLines().joinToString("\n")
            assertTrue(journal, journal.contains("RX 0x102 InitInfo"))
            assertTrue(journal, journal.contains("TX 0x105 marker ff 55 02 00 ee 10 (#1)"))
            assertTrue(journal, journal.contains("TX 0x105 4 bytes: ff 5a 00 1a"))
        } finally {
            link.close()
        }
    }

    @Test
    fun `bytes before the marker answer are dropped so CarPlay still reads the marker first`() {
        val d = daemon(echoType = 1, junkBeforeEcho = byteArrayOf(0x00, 0xFF.toByte(), 0x00))
        val link = ModuleCarPlayRoute.connectTo(HOST, d.port, 9_000, { false }, {})
        try {
            assertArrayEquals(Iap2Detect.MARKER, readFully(link, 6))
        } finally {
            link.close()
        }
    }

    @Test
    fun `modes are tried in turn, and the one that answered goes first next time`() {
        val d = daemon(echoType = 3)
        ModuleCarPlayRoute.connectTo(HOST, d.port, 6_000, { false }, {}).close()
        assertEquals(listOf(1, 3), d.initTypes())
        assertEquals(listOf(1, 3), d.reconnTypes())
        val again = daemon(echoType = 3)
        ModuleCarPlayRoute.connectTo(HOST, again.port, 6_000, { false }, {}).close()
        assertEquals(listOf(3), again.initTypes())
    }

    @Test
    fun `a daemon that never greets is busy, and no other mode is tried`() {
        val d = daemon(greet = false)
        val started = System.nanoTime()
        val error = try {
            ModuleCarPlayRoute.connectTo(HOST, d.port, 30_000, { false }, {})
            fail("linked a silent daemon")
            return
        } catch (e: ModuleCarPlayRoute.ModuleRouteException) {
            e
        }
        val tookMs = (System.nanoTime() - started) / 1_000_000L
        assertEquals(ModuleCarPlayRoute.Failure.BUSY, error.failure)
        assertTrue(error.message, error.message!!.contains("another app holds the car's Bluetooth service?"))
        assertTrue("waited $tookMs ms", tookMs in 2_500L..6_000L)
        assertEquals(1, d.connections.get())
        assertTrue("no RequestReconn to a daemon that did not serve us", d.reconnTypes().isEmpty())
    }

    @Test
    fun `nothing listening fails at once, in plain words`() {
        val port = freePort()
        val started = System.nanoTime()
        val error = try {
            ModuleCarPlayRoute.connectTo(HOST, port, 30_000, { false }, {})
            fail("linked nothing")
            return
        } catch (e: ModuleCarPlayRoute.ModuleRouteException) {
            e
        }
        assertEquals(ModuleCarPlayRoute.Failure.NOT_LISTENING, error.failure)
        assertTrue(error.message, error.message!!.startsWith("The car's Bluetooth cannot be used by apps on this head unit"))
        // No greeting wait and no other mode: one refused connect (instant on Linux, ~1-2 s on Windows).
        val tookMs = (System.nanoTime() - started) / 1_000_000L
        assertTrue("took $tookMs ms", tookMs < 3_000L)
        assertEquals(ModuleCarPlayRoute.Failure.NOT_LISTENING, ModuleCarPlayRoute.lastFailure)
    }

    @Test
    fun `this app's wireless Android Auto on the daemon stops the start before any dial`() {
        val d = daemon()
        ZbtDaemonReachability.setCarrierLive(true)
        val error = try {
            ModuleCarPlayRoute.connectTo(HOST, d.port, 30_000, { false }, {})
            fail("dialled past our own carrier")
            return
        } catch (e: ModuleCarPlayRoute.ModuleRouteException) {
            e
        }
        assertEquals(ModuleCarPlayRoute.Failure.ANDROID_AUTO_HOLDS, error.failure)
        assertEquals("Wireless Android Auto is using the car's Bluetooth", error.message)
        Thread.sleep(200)
        assertEquals(0, d.connections.get())
    }

    @Test
    fun `no answer in any mode says what each mode got`() {
        val d = daemon(echoType = null, phone = linkInfo2(connected = true))
        val error = try {
            ModuleCarPlayRoute.connectTo(HOST, d.port, 4_500, { false }, {})
            fail("linked without a marker answer")
            return
        } catch (e: ModuleCarPlayRoute.ModuleRouteException) {
            e
        }
        assertEquals(ModuleCarPlayRoute.Failure.NO_CARPLAY, error.failure)
        assertTrue(error.message, error.message!!.contains("mode 1:"))
        assertTrue(error.message, error.message!!.contains("mode 8:"))
        assertTrue(error.message, error.message!!.contains("\"Test iPhone\""))
        assertEquals(listOf(1, 3, 8), d.initTypes())
    }

    // ---------------------------------------------------------------------------------------------
    // localAddress
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `the module's address comes from the greeting, in colon form, without sending anything`() {
        val d = daemon()
        assertEquals("00:02:5B:D3:50:BC", ModuleCarPlayRoute.localAddressAt(HOST, d.port) {})
        Thread.sleep(200)
        assertTrue("nothing sent: ${d.frames.map { it.first }}", d.frames.isEmpty())
        // Kept: no second dial.
        assertEquals("00:02:5B:D3:50:BC", ModuleCarPlayRoute.localAddressAt(HOST, d.port) {})
        assertEquals(1, d.connections.get())
    }

    @Test
    fun `no address from a busy or missing daemon`() {
        assertNull(ModuleCarPlayRoute.localAddressAt(HOST, daemon(greet = false).port) {})
        assertNull(ModuleCarPlayRoute.localAddressAt(HOST, freePort()) {})
    }

    // ---------------------------------------------------------------------------------------------
    // probe
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `the check finds CarPlay, with the mode and the answer`() {
        val d = daemon(echoType = 1, phone = linkInfo2(connected = true))
        val o = ModuleCarPlayRoute.probeAt(HOST, d.port, 3_000, Long.MAX_VALUE) { true }
        assertEquals(ModuleProbeOutcome.Kind.CARPLAY_OK, o.kind)
        assertEquals(1, o.enableType)
        assertEquals("ff 55 02 00 ee 10", o.firstBytes)
        assertEquals("Test iPhone", o.phone?.label())
        assertEquals(o, ModuleCarPlayRoute.lastProbe)
    }

    @Test
    fun `the check says no CarPlay when the connected phone never answers`() {
        val d = daemon(echoType = null, phone = linkInfo2(connected = true))
        val o = ModuleCarPlayRoute.probeAt(HOST, d.port, 1_200, Long.MAX_VALUE) { true }
        assertEquals(ModuleProbeOutcome.Kind.NO_CARPLAY, o.kind)
        assertEquals("Test iPhone", o.phone?.label())
        assertEquals(listOf(1, 3, 8), o.tried.map { it.enableType })
    }

    @Test
    fun `the check says no phone when the module reports none`() {
        val d = daemon(echoType = null, phone = linkInfo2(connected = false))
        val o = ModuleCarPlayRoute.probeAt(HOST, d.port, 1_200, Long.MAX_VALUE) { true }
        assertEquals(ModuleProbeOutcome.Kind.NO_PHONE, o.kind)
    }

    @Test
    fun `the check says busy, and stops, when the daemon does not greet`() {
        val d = daemon(greet = false)
        val o = ModuleCarPlayRoute.probeAt(HOST, d.port, 8_000, Long.MAX_VALUE) { true }
        assertEquals(ModuleProbeOutcome.Kind.BUSY, o.kind)
        assertEquals(1, o.tried.size)
        assertEquals(1, d.connections.get())
    }

    @Test
    fun `the check says there is no service when nothing listens`() {
        val o = ModuleCarPlayRoute.probeAt(HOST, freePort(), 8_000, Long.MAX_VALUE) { true }
        assertEquals(ModuleProbeOutcome.Kind.NOT_LISTENING, o.kind)
    }

    @Test
    fun `the check does not dial while this app's Android Auto holds the daemon`() {
        val d = daemon()
        ZbtDaemonReachability.setCarrierWantsClient(true)
        val o = ModuleCarPlayRoute.probeAt(HOST, d.port, 8_000, Long.MAX_VALUE) { true }
        assertEquals(ModuleProbeOutcome.Kind.BUSY, o.kind)
        assertTrue(o.ownAndroidAuto)
        Thread.sleep(200)
        assertEquals(0, d.connections.get())
    }

    // ---------------------------------------------------------------------------------------------
    // The fake daemon
    // ---------------------------------------------------------------------------------------------

    /** `LinkInfo2` naming a phone, as the module sends it. */
    private fun linkInfo2(connected: Boolean): ByteArray =
        ZbtMessages.varintField(1, ZbtMessages.LINK_INFO2) +
            ZbtMessages.varintField(2, 2) +
            ZbtMessages.varintField(3, if (connected) 1 else 0) +
            ZbtMessages.varintField(4, 1) +
            stringField(5, "00025BD350BC") + stringField(6, "CAR8032") +
            stringField(7, "A4C3F0112233") + stringField(8, "Test iPhone")

    private fun stringField(field: Int, value: String): ByteArray {
        val bytes = value.toByteArray()
        return ZbtMessages.varint((field shl 3) or 2) + ZbtMessages.varint(bytes.size) + bytes
    }

    /**
     * A one-client daemon in `gocsdk_zj`'s framing. It greets each client (InitInfo), answers
     * RequestReconn with [phone] (LinkInfo2) when given, and plays an iPhone that answers the iAP2
     * marker with the marker, but only after RequestInit for [echoType].
     */
    private class FakeDaemon(
        private val greet: Boolean,
        private val echoType: Int?,
        private val junkBeforeEcho: ByteArray,
        private val splitEcho: Boolean,
        private val phone: ByteArray?,
    ) : Closeable {
        private val server = ServerSocket(0, 8, InetAddress.getByName(HOST))
        private val clients = CopyOnWriteArrayList<Socket>()
        val port: Int = server.localPort
        val connections = AtomicInteger()
        val frames = CopyOnWriteArrayList<Pair<Int, ByteArray>>()

        init {
            Thread({
                while (!server.isClosed) {
                    val socket = try { server.accept() } catch (_: Exception) { break }
                    connections.incrementAndGet()
                    clients += socket
                    Thread({ serve(socket) }, "fake-daemon-client").apply { isDaemon = true; start() }
                }
            }, "fake-daemon").apply { isDaemon = true; start() }
        }

        private fun serve(socket: Socket) {
            try {
                val out = socket.getOutputStream()
                val input = DataInputStream(socket.getInputStream())
                if (greet) send(out, ZbtMessages.INIT_INFO, initInfo())
                var type = -1
                var echoed = false
                while (true) {
                    val header = ByteArray(ZbtFraming.HEADER_SIZE)
                    input.readFully(header)
                    val id = ZbtFraming.decodeMsgId(header)
                    val body = ByteArray(ZbtFraming.decodeBodySize(header))
                    input.readFully(body)
                    frames += id to body
                    if (!greet) continue  // busy: reads, never answers
                    when (id) {
                        ZbtMessages.REQUEST_INIT -> type = ZbtMessages.parse(body)?.int(2) ?: -1
                        ZbtMessages.REQUEST_RECONN -> phone?.let { send(out, ZbtMessages.LINK_INFO2, it) }
                        ZbtMessages.RFCOMM_DATA -> if (!echoed && type == echoType && Iap2Detect.startsWithMarker(body)) {
                            echoed = true
                            val reply = junkBeforeEcho + Iap2Detect.MARKER
                            if (splitEcho) {
                                send(out, ZbtMessages.RFCOMM_DATA, reply.copyOfRange(0, 3))
                                send(out, ZbtMessages.RFCOMM_DATA, reply.copyOfRange(3, reply.size))
                            } else {
                                send(out, ZbtMessages.RFCOMM_DATA, reply)
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                // The client went away.
            } finally {
                try { socket.close() } catch (_: Exception) { }
            }
        }

        private fun initInfo(): ByteArray =
            ZbtMessages.varintField(1, ZbtMessages.INIT_INFO) +
                field(2, "rraefdav-spda-4305-984b-aetd69722001") + field(3, "CAR8032") + field(4, "00025BD350BC")

        private fun field(number: Int, value: String): ByteArray {
            val bytes = value.toByteArray()
            return ZbtMessages.varint((number shl 3) or 2) + ZbtMessages.varint(bytes.size) + bytes
        }

        @Synchronized
        private fun send(out: OutputStream, id: Int, body: ByteArray) {
            out.write(ZbtFraming.encodeFrame(body, id))
            out.flush()
        }

        fun initTypes(): List<Int> = frames.filter { it.first == ZbtMessages.REQUEST_INIT }
            .mapNotNull { ZbtMessages.parse(it.second)?.int(2) }

        fun reconnTypes(): List<Int> = frames.filter { it.first == ZbtMessages.REQUEST_RECONN }
            .mapNotNull { ZbtMessages.parse(it.second)?.int(3) }

        fun markers(): Int = frames.count { it.first == ZbtMessages.RFCOMM_DATA && Iap2Detect.startsWithMarker(it.second) }

        fun awaitFrame(timeoutMs: Long = 3_000, match: (Int, ByteArray) -> Boolean) {
            val end = System.nanoTime() + timeoutMs * 1_000_000L
            while (System.nanoTime() < end) {
                if (frames.any { match(it.first, it.second) }) return
                Thread.sleep(20)
            }
            fail("the daemon never received the expected frame; got ${frames.map { "0x${Integer.toHexString(it.first)}" }}")
        }

        override fun close() {
            try { server.close() } catch (_: Exception) { }
            clients.forEach { try { it.close() } catch (_: Exception) { } }
        }
    }

    private companion object {
        const val HOST = "127.0.0.1"
    }
}
