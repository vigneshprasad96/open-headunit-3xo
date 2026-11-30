package com.andrerinas.openheadunit.carplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The socket table is how the report tells "this unit has no module daemon" from "something else holds
 * it" without dialling the daemon (which serves one client at a time).
 */
class ModuleFactsTest {

    private val header = "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode"

    private val tcp = listOf(
        header,
        // The daemon listening on 127.0.0.1:3152 as the Bluetooth uid.
        "   0: 0100007F:0C50 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1002        0 12345 1 0000000000000000 100 0 0 10 0",
        // A client (another app) connected to it from port 40000.
        "   1: 0100007F:9C40 0100007F:0C50 01 00000000:00000000 00:00000000 00000000 10057        0 23456 1 0000000000000000 20 4 30 10 -1",
        // Something unrelated on 8080.
        "   2: 00000000:1F90 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 34567 1 0000000000000000 100 0 0 10 0",
        "garbage line",
    )

    private val tcp6 = listOf(
        header,
        "   0: 0000000000000000FFFF00000100007F:E14D 00000000000000000000000000000000:0000 0A 00000000:00000000 00:00000000 00000000  1002        0 45678 1 0000000000000000 100 0 0 10 0",
    )

    private val ports = setOf(ModuleFacts.DAEMON_PORT, ModuleFacts.ZJ_PORT)

    @Test
    fun `rows on the daemon's port are read, others skipped`() {
        val rows = ModuleFacts.parseTcp("tcp", tcp, ports)
        assertEquals(2, rows.size)
        val listen = rows[0]
        assertEquals("127.0.0.1", listen.localAddress)
        assertEquals(3152, listen.localPort)
        assertEquals("LISTEN", listen.state)
        assertTrue(listen.listening)
        assertEquals(1002, listen.uid)
        val client = rows[1]
        assertEquals(40000, client.localPort)
        assertEquals(3152, client.remotePort)
        assertEquals("ESTABLISHED", client.state)
        assertEquals(10057, client.uid)
    }

    @Test
    fun `tcp6 rows decode IPv4-mapped addresses`() {
        val rows = ModuleFacts.parseTcp("tcp6", tcp6, ports)
        assertEquals(1, rows.size)
        assertEquals("::ffff:127.0.0.1", rows[0].localAddress)
        assertEquals(57677, rows[0].localPort)
        assertEquals("::", rows[0].remoteAddress)
    }

    @Test
    fun `addresses and states decode`() {
        assertEquals("127.0.0.1", ModuleFacts.decodeAddress("0100007F"))
        assertEquals("0.0.0.0", ModuleFacts.decodeAddress("00000000"))
        assertEquals("LISTEN", ModuleFacts.tcpState("0A"))
        assertEquals("ESTABLISHED", ModuleFacts.tcpState("01"))
        assertEquals("TIME_WAIT", ModuleFacts.tcpState("06"))
        assertEquals("state ZZ", ModuleFacts.tcpState("ZZ"))
    }

    @Test
    fun `uids name their app, or say the uid`() {
        assertEquals("com.example.link", ModuleFacts.owner(10057) { "com.example.link" })
        assertEquals("uid 10057", ModuleFacts.owner(10057) { null })
        assertEquals("uid 10057", ModuleFacts.owner(10057) { error("no package manager") })
        assertEquals("root", ModuleFacts.owner(0) { null })
    }

    private fun facts(sockets: List<Pair<ModuleFacts.TcpRow, String>>?) = ModuleFacts.Facts(
        files = ModuleFacts.FILES.associateWith { it == "/system/bin/gocsdk" || it == "/dev/ttyS3" },
        properties = ModuleFacts.PROPERTIES.associateWith { if (it == "bt.goc.type") "goc" else "" },
        sockets = sockets,
        socketsNote = if (sockets == null) "/proc/net/tcp unreadable (FileNotFoundException)" else null,
        packages = listOf("com.tw.bt 1.0"),
        androidBluetooth = "name \"T3\"",
        problems = emptyList(),
    )

    @Test
    fun `a listening daemon and its client are reported`() {
        val rows = ModuleFacts.parseTcp("tcp", tcp, ports)
        val f = facts(rows.map { it to ModuleFacts.owner(it.uid) { uid -> if (uid == 10057) "com.example.link" else null } })
        assertEquals(true, f.daemonListening)
        assertEquals(listOf("com.example.link"), f.daemonClients)
        assertTrue(f.summary(), f.summary().startsWith("port 3152 listening; connected: com.example.link"))
    }

    @Test
    fun `no daemon is said plainly, with what the unit has instead`() {
        val f = facts(emptyList())
        assertEquals(false, f.daemonListening)
        assertTrue(f.daemonClients.isEmpty())
        assertEquals(listOf("gocsdk", "ttyS3"), f.found)
        assertEquals("nothing listens on 127.0.0.1:3152; found: gocsdk, ttyS3; bt.goc.type=goc", f.summary())
        assertTrue(f.lines().any { it == "sockets on 3152/57677: none" })
    }

    @Test
    fun `an unreadable socket table leaves the answer open`() {
        val f = facts(null)
        assertNull(f.daemonListening)
        assertFalse(f.summary().contains("nothing listens"))
        assertTrue(f.lines().any { it.contains("unreadable") })
    }
}
