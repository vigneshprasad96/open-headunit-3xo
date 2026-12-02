package com.andrerinas.openheadunit.carplay.console

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * The laptop console's server over a real socket: the code gate, routing, the body and query, a
 * streamed shell command and its time limit. Plain JVM, so the shell is the PC's own `sh`.
 */
class ConsoleServerTest {

    private lateinit var server: ConsoleServer
    private var port = 0

    @Before
    fun setUp() {
        server = ConsoleServer("ABCD2345", mapOf(
            "/echo" to { request, response -> response.text("${request.method} ${request.query["x"]} ${request.bodyText()}") },
            "/sh" to { request, response ->
                val seconds = request.int("t", 30, 1..600)
                val outcome = ConsoleShell.run(listOf("sh", "-c", request.bodyText()), seconds, response.begin())
                response.text("\n" + outcome.summary(seconds))
            },
        ))
        port = server.start(0)
    }

    @After
    fun tearDown() = server.stop()

    private fun call(path: String, body: String? = null, code: String? = "ABCD2345"): Pair<Int, String> {
        val sep = if ('?' in path) '&' else '?'
        val url = URL("http://127.0.0.1:$port$path" + (code?.let { "${sep}code=$it" } ?: ""))
        val connection = url.openConnection() as HttpURLConnection
        connection.connectTimeout = 3000
        connection.readTimeout = 10000
        if (body != null) {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.outputStream.use { it.write(body.toByteArray()) }
        }
        val status = connection.responseCode
        val stream = if (status < 400) connection.inputStream else connection.errorStream
        val out = ByteArrayOutputStream()
        stream?.use { it.copyTo(out) }
        return status to out.toString("UTF-8")
    }

    @Test
    fun wrongOrMissingCodeIsRefused() {
        assertEquals(403, call("/echo", code = "WRONG123").first)
        assertEquals(403, call("/echo", code = null).first)
    }

    @Test
    fun codeIgnoresCaseSpacesAndDashes() {
        assertTrue(ConsoleServer.sameCode("abcd-2345", "ABCD2345"))
        assertTrue(ConsoleServer.sameCode(" ABCD 2345 ", "ABCD2345"))
        assertFalse(ConsoleServer.sameCode("", "ABCD2345"))
        assertFalse(ConsoleServer.sameCode("ABCD234", "ABCD2345"))
        assertEquals(200, call("/echo", code = "abcd-2345").first)
    }

    @Test
    fun unknownPathListsTheCommands() {
        val (status, text) = call("/nope")
        assertEquals(404, status)
        assertTrue(text, text.contains("/echo") && text.contains("/sh"))
    }

    @Test
    fun queryIsDecodedAndBodyIsRead() {
        val (status, text) = call("/echo?x=a%20b%2Fc", body = "hello")
        assertEquals(200, status)
        assertEquals("POST a b/c hello", text)
    }

    @Test
    fun shellOutputStreamsWithItsExitCode() {
        val (status, text) = call("/sh", body = "echo one; echo two >&2; exit 3")
        assertEquals(200, status)
        assertTrue(text, text.contains("one") && text.contains("two"))
        assertTrue(text, text.trim().endsWith("[exit 3]"))
    }

    @Test
    fun shellIsStoppedAtItsTimeLimit() {
        val started = System.currentTimeMillis()
        val (_, text) = call("/sh?t=1", body = "echo start; sleep 20; echo never")
        assertTrue(text, text.contains("start"))
        assertFalse(text, text.contains("never"))
        assertTrue(text, text.trim().endsWith("[stopped after 1 s]"))
        assertTrue("took ${System.currentTimeMillis() - started} ms", System.currentTimeMillis() - started < 8000)
    }
}
