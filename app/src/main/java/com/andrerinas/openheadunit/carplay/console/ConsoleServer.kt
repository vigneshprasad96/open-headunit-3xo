package com.andrerinas.openheadunit.carplay.console

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A tiny HTTP server for the laptop console (plain JVM, no Android, so it is unit-tested on the PC).
 *
 * The head unit gives no ADB here (its USB port is host-only and there is no network debugging), so
 * the app itself lets a laptop on the same Wi-Fi run commands as this app, read device lines, copy
 * files both ways and hand a new build to the installer. Every request must carry the code shown on
 * the head unit (`?code=` or an `X-Code` header); a wrong code waits half a second, to slow guessing.
 * Responses stream as they are produced and end when the connection closes (curl-friendly).
 */
class ConsoleServer(
    private val code: String,
    private val routes: Map<String, (ConsoleRequest, ConsoleResponse) -> Unit>,
    private val log: (String) -> Unit = {},
) {
    @Volatile private var socket: ServerSocket? = null

    val port: Int get() = socket?.localPort ?: -1
    val running: Boolean get() = socket?.isClosed == false

    /** Binds on all interfaces at [preferredPort] or one of the nine after it; returns the port. */
    fun start(preferredPort: Int): Int {
        var failure: IOException? = null
        for (candidate in preferredPort until preferredPort + 10) {
            val server = ServerSocket()
            try {
                server.reuseAddress = true
                server.bind(InetSocketAddress(candidate))
                socket = server
                break
            } catch (e: IOException) {
                runCatching { server.close() }
                failure = e
            }
        }
        val server = socket ?: throw failure ?: IOException("no free port")
        Thread({ acceptLoop(server) }, "console-accept").apply { isDaemon = true }.start()
        return server.localPort
    }

    fun stop() {
        runCatching { socket?.close() }
        socket = null
    }

    private fun acceptLoop(server: ServerSocket) {
        while (!server.isClosed) {
            val client = try {
                server.accept()
            } catch (_: IOException) {
                break
            }
            Thread({ serve(client) }, "console-client").apply { isDaemon = true }.start()
        }
    }

    private fun serve(client: Socket) {
        client.use { connection ->
            connection.soTimeout = 30_000
            val request = try {
                ConsoleRequest.read(BufferedInputStream(connection.getInputStream()))
            } catch (_: Exception) {
                return
            }
            val response = ConsoleResponse(connection.getOutputStream())
            try {
                if (!sameCode(request.code, code)) {
                    Thread.sleep(500)
                    response.fail(403, "wrong code")
                    return
                }
                val route = routes[request.path]
                if (route == null) {
                    response.fail(404, "unknown: ${request.path} (try: ${routes.keys.sorted().joinToString(" ")})")
                    return
                }
                log("${request.method} ${request.path}")
                connection.soTimeout = 0 // commands and listens may run for minutes
                route(request, response)
            } catch (_: IOException) {
                // the laptop hung up
            } catch (e: Throwable) {
                runCatching { response.text("\n[error] $e\n") }
            } finally {
                runCatching { response.finish() }
            }
        }
    }

    companion object {
        /** Compares in constant time, ignoring case, spaces and dashes the driver may type. */
        fun sameCode(given: String?, expected: String): Boolean {
            val a = normalise(given ?: return false).toByteArray()
            val b = normalise(expected).toByteArray()
            return a.isNotEmpty() && MessageDigest.isEqual(a, b)
        }

        fun normalise(code: String) = code.uppercase().filter { it.isLetterOrDigit() }
    }
}

/** One request: the method, path, decoded query, lower-cased headers and a body of Content-Length bytes. */
class ConsoleRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val headers: Map<String, String>,
    val body: InputStream,
    val length: Long,
) {
    val code: String? get() = query["code"] ?: headers["x-code"]

    fun bodyText(limit: Int = 1 shl 20): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (out.size() < limit) {
            val n = body.read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toString("UTF-8")
    }

    /** A whole number from the query, kept within [range]. */
    fun int(name: String, default: Int, range: IntRange): Int =
        (query[name]?.toIntOrNull() ?: default).coerceIn(range)

    companion object {
        fun read(input: BufferedInputStream): ConsoleRequest {
            val requestLine = readLine(input) ?: throw IOException("empty request")
            val parts = requestLine.split(' ')
            if (parts.size < 2) throw IOException("bad request line")
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                if (headers.size > 64) throw IOException("too many headers")
            }
            val target = parts[1]
            val path = target.substringBefore('?')
            val query = if ('?' in target) {
                target.substringAfter('?').split('&').filter { it.isNotEmpty() }.associate { pair ->
                    decode(pair.substringBefore('=')) to decode(pair.substringAfter('=', ""))
                }
            } else {
                emptyMap()
            }
            val length = headers["content-length"]?.toLongOrNull() ?: 0L
            return ConsoleRequest(parts[0].uppercase(), path, query, headers, Limited(input, length), length)
        }

        private fun decode(s: String) = URLDecoder.decode(s, "UTF-8")

        /** One CRLF- or LF-ended line of at most 8 KB, or null at the end of the stream. */
        private fun readLine(input: InputStream): String? {
            val out = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b < 0) return if (out.size() == 0) null else out.toString("UTF-8")
                if (b == '\n'.code) break
                if (b != '\r'.code) out.write(b)
                if (out.size() > 8192) throw IOException("line too long")
            }
            return out.toString("UTF-8")
        }
    }

    private class Limited(private val input: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int {
            if (left <= 0) return -1
            val b = input.read()
            if (b >= 0) left--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = input.read(b, off, minOf(len.toLong(), left).toInt())
            if (n > 0) left -= n
            return n
        }
    }
}

/** Writes the status line and headers on first use, then streams the body. */
class ConsoleResponse(private val out: OutputStream) {
    private var started = false

    fun begin(status: Int = 200, type: String = "text/plain; charset=utf-8", length: Long = -1): OutputStream {
        if (!started) {
            started = true
            val reason = when (status) {
                200 -> "OK"
                400 -> "Bad Request"
                403 -> "Forbidden"
                404 -> "Not Found"
                else -> "Error"
            }
            val head = StringBuilder("HTTP/1.1 $status $reason\r\nContent-Type: $type\r\nConnection: close\r\n")
            if (length >= 0) head.append("Content-Length: $length\r\n")
            head.append("\r\n")
            out.write(head.toString().toByteArray())
            out.flush()
        }
        return out
    }

    fun text(s: String) {
        begin().write(s.toByteArray())
        out.flush()
    }

    fun fail(status: Int, message: String) {
        begin(status)
        text(message + "\n")
    }

    fun finish() {
        begin()
        out.flush()
    }
}

/** Runs a command, streaming its output (stderr merged) into [sink], killed after [timeoutSeconds]. */
object ConsoleShell {
    class Outcome(val exit: Int?, val timedOut: Boolean) {
        fun summary(timeoutSeconds: Int) =
            if (timedOut) "[stopped after $timeoutSeconds s]" else "[exit ${exit ?: "?"}]"
    }

    fun run(command: List<String>, timeoutSeconds: Int, sink: OutputStream): Outcome {
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        runCatching { process.outputStream.close() }
        val timedOut = AtomicBoolean(false)
        val killer = Thread {
            try {
                Thread.sleep(timeoutSeconds * 1000L)
                timedOut.set(true)
                process.destroy()
                // A child of `sh -c` (logcat, cat) can keep the pipe open after sh dies: unblock the read.
                runCatching { process.inputStream.close() }
            } catch (_: InterruptedException) {
            }
        }.apply {
            isDaemon = true
            start()
        }
        try {
            val buffer = ByteArray(8192)
            val input = process.inputStream
            while (true) {
                val n = try {
                    input.read(buffer)
                } catch (e: IOException) {
                    if (timedOut.get()) -1 else throw e
                }
                if (n < 0) break
                sink.write(buffer, 0, n)
                sink.flush()
            }
            val exit = if (timedOut.get()) null else process.waitFor()
            return Outcome(exit, timedOut.get())
        } finally {
            killer.interrupt()
            process.destroy()
        }
    }
}
