package com.jayveerraj.fileshare.net

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

class HttpRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    /** Header names are lowercase. */
    val headers: Map<String, String>,
    val body: InputStream,
    val remoteIp: String,
    /** Fingerprint of the client certificate, if the client sent one over TLS. */
    val clientFingerprint: String?,
)

class HttpResponse(
    val status: Int,
    val body: ByteArray = ByteArray(0),
    val contentType: String? = null,
    val headers: Map<String, String> = emptyMap(),
    /** For large bodies: the length, and a writer that streams exactly that many bytes. */
    val streamLength: Long = -1,
    val writer: ((java.io.OutputStream) -> Unit)? = null,
) {
    val contentLength: Long get() = if (writer != null) streamLength else body.size.toLong()

    companion object {
        fun json(json: org.json.JSONObject, status: Int = 200) =
            HttpResponse(status, json.toString().toByteArray(Charsets.UTF_8), "application/json")

        fun text(status: Int, message: String) =
            HttpResponse(status, message.toByteArray(Charsets.UTF_8), "text/plain; charset=utf-8")

        fun html(status: Int, page: String) =
            HttpResponse(status, page.toByteArray(Charsets.UTF_8), "text/html; charset=utf-8", SECURITY_HEADERS)

        /** The web page is self-contained: nothing may be loaded from elsewhere, and it can't be framed. */
        private val SECURITY_HEADERS = mapOf(
            "Content-Security-Policy" to "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'; img-src 'self' data:; form-action 'none'; frame-ancestors 'none'",
            "X-Content-Type-Options" to "nosniff",
            "Referrer-Policy" to "no-referrer",
            "Cache-Control" to "no-store",
        )
    }
}

/**
 * A small HTTP/1.1 server. Request bodies are streamed to the handler (fixed length or chunked),
 * so multi-gigabyte uploads never sit in memory. Keep-alive is supported.
 */
class HttpServer(
    private val sslContext: SSLContext?,
    private val handler: (HttpRequest) -> HttpResponse,
    private val requireClientCertificate: Boolean = false,
) {
    private var serverSocket: ServerSocket? = null
    private var executor: ExecutorService? = null
    private val connections = Semaphore(MAX_CONNECTIONS)
    private val openSockets = java.util.Collections.synchronizedSet(HashSet<Socket>())

    val port: Int get() = serverSocket?.localPort ?: -1

    /** Binds to the first free port of [ports] (0 for any) and returns it. */
    @Synchronized
    fun start(ports: List<Int>): Int {
        check(serverSocket == null)
        var lastError: IOException? = null
        for (port in ports) {
            val socket = try {
                createServerSocket(port)
            } catch (e: IOException) {
                lastError = e
                continue
            }
            serverSocket = socket
            val pool = Executors.newCachedThreadPool { r -> Thread(r, "http").apply { isDaemon = true } }
            executor = pool
            pool.execute { acceptLoop(socket, pool) }
            return socket.localPort
        }
        throw lastError ?: IOException("No port")
    }

    @Synchronized
    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        synchronized(openSockets) { openSockets.forEach { runCatching { it.close() } } }
        executor?.shutdownNow()
        executor = null
    }

    private fun createServerSocket(port: Int): ServerSocket {
        val socket = if (sslContext != null) {
            (sslContext.serverSocketFactory.createServerSocket() as SSLServerSocket).apply {
                // LocalSend clients present their own certificate, which proves their fingerprint.
                if (requireClientCertificate) needClientAuth = true else wantClientAuth = true
            }
        } else {
            ServerSocket()
        }
        socket.reuseAddress = true
        try {
            socket.bind(InetSocketAddress(port), 64)
        } catch (e: IOException) {
            socket.close()
            throw e
        }
        return socket
    }

    private fun acceptLoop(server: ServerSocket, pool: ExecutorService) {
        while (!server.isClosed) {
            val socket = try {
                server.accept()
            } catch (e: IOException) {
                break
            }
            if (!connections.tryAcquire()) {
                runCatching { socket.close() }
                continue
            }
            try {
                pool.execute {
                    try {
                        serve(socket)
                    } finally {
                        connections.release()
                    }
                }
            } catch (e: Exception) {
                connections.release()
                runCatching { socket.close() }
            }
        }
    }

    private fun serve(socket: Socket) {
        openSockets.add(socket)
        try {
            socket.soTimeout = READ_TIMEOUT_MS
            socket.tcpNoDelay = true
            val input = BufferedInputStream(socket.getInputStream(), BUFFER_SIZE)
            val output = BufferedOutputStream(socket.getOutputStream(), 16 * 1024)
            val remoteIp = socket.inetAddress.hostAddress ?: ""
            var clientFingerprint: String? = null
            var handshakeDone = false
            while (true) {
                val head = readHead(input) ?: return
                if (!handshakeDone && socket is SSLSocket) {
                    clientFingerprint = try {
                        socket.session.peerCertificates.firstOrNull()?.let(Identity::fingerprintOf)
                    } catch (e: SSLPeerUnverifiedException) {
                        null
                    }
                    handshakeDone = true
                }
                val requestLine = head.first().split(' ')
                if (requestLine.size < 3) {
                    write(output, HttpResponse.text(400, "Bad request"), keepAlive = false)
                    return
                }
                val headers = HashMap<String, String>()
                for (line in head.drop(1)) {
                    val colon = line.indexOf(':')
                    if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
                val body: BodyStream = when {
                    headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true -> ChunkedBody(input)
                    headers["content-length"] != null -> {
                        val length = headers["content-length"]!!.toLongOrNull()
                        if (length == null || length < 0) {
                            write(output, HttpResponse.text(400, "Bad length"), keepAlive = false)
                            return
                        }
                        FixedLengthBody(input, length)
                    }
                    else -> FixedLengthBody(input, 0)
                }
                if (headers["expect"].equals("100-continue", ignoreCase = true)) {
                    output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.US_ASCII))
                    output.flush()
                }
                val target = requestLine[1]
                val queryStart = target.indexOf('?')
                val request = HttpRequest(
                    method = requestLine[0].uppercase(),
                    path = if (queryStart < 0) target else target.substring(0, queryStart),
                    query = if (queryStart < 0) emptyMap() else parseQuery(target.substring(queryStart + 1)),
                    headers = headers,
                    body = body,
                    remoteIp = remoteIp,
                    clientFingerprint = clientFingerprint,
                )
                val response = try {
                    handler(request)
                } catch (e: Exception) {
                    HttpResponse.text(500, "Internal error")
                }
                // An unread body (e.g. a rejected upload) is never drained: the connection is closed instead.
                val keepAlive = body.isFinished &&
                    !headers["connection"].equals("close", ignoreCase = true) &&
                    requestLine[2].uppercase() == "HTTP/1.1"
                write(output, response, keepAlive, headOnly = request.method == "HEAD")
                if (!keepAlive) return
            }
        } catch (e: Exception) {
            // Connection dropped, timed out or sent something malformed.
        } finally {
            openSockets.remove(socket)
            runCatching { socket.close() }
        }
    }

    private fun write(output: BufferedOutputStream, response: HttpResponse, keepAlive: Boolean, headOnly: Boolean = false) {
        val head = StringBuilder()
            .append("HTTP/1.1 ").append(response.status).append(' ').append(reason(response.status)).append("\r\n")
            .append("Content-Length: ").append(response.contentLength).append("\r\n")
            .append("Connection: ").append(if (keepAlive) "keep-alive" else "close").append("\r\n")
        response.contentType?.let { head.append("Content-Type: ").append(it).append("\r\n") }
        for ((name, value) in response.headers) {
            // Header values come from this app, but never let one break the response apart.
            head.append(name).append(": ").append(value.replace(Regex("[\r\n]"), " ")).append("\r\n")
        }
        head.append("\r\n")
        output.write(head.toString().toByteArray(Charsets.UTF_8))
        if (!headOnly) {
            val writer = response.writer
            if (writer != null) writer(output) else output.write(response.body)
        }
        output.flush()
    }

    companion object {
        private const val MAX_CONNECTIONS = 64
        private const val READ_TIMEOUT_MS = 60_000
        internal const val BUFFER_SIZE = 256 * 1024
        private const val MAX_HEAD = 32 * 1024

        /** Request line and headers, or null if the connection was closed before a new request. */
        internal fun readHead(input: InputStream): List<String>? {
            val lines = ArrayList<String>()
            val line = StringBuilder()
            var total = 0
            while (true) {
                val b = try {
                    input.read()
                } catch (e: SocketException) {
                    -1
                }
                if (b < 0) {
                    if (lines.isEmpty() && line.isEmpty()) return null
                    throw IOException("Connection closed in headers")
                }
                if (++total > MAX_HEAD) throw IOException("Headers too large")
                when (b) {
                    '\r'.code -> Unit
                    '\n'.code -> {
                        if (line.isEmpty()) {
                            if (lines.isEmpty()) continue // Tolerate blank lines between requests.
                            return lines
                        }
                        lines.add(line.toString())
                        line.setLength(0)
                    }
                    else -> line.append(b.toChar())
                }
            }
        }

        internal fun parseQuery(query: String): Map<String, String> = query.split('&')
            .filter { it.isNotEmpty() }
            .associate {
                val eq = it.indexOf('=')
                if (eq < 0) decode(it) to "" else decode(it.substring(0, eq)) to decode(it.substring(eq + 1))
            }

        private fun decode(value: String) = URLDecoder.decode(value, "UTF-8")

        private fun reason(status: Int) = when (status) {
            200 -> "OK"
            204 -> "No Content"
            206 -> "Partial Content"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            409 -> "Conflict"
            416 -> "Range Not Satisfiable"
            422 -> "Unprocessable Entity"
            429 -> "Too Many Requests"
            else -> "Error"
        }
    }
}

internal abstract class BodyStream : InputStream() {
    abstract val isFinished: Boolean
}

internal class FixedLengthBody(private val input: InputStream, length: Long) : BodyStream() {
    private var remaining = length
    override val isFinished get() = remaining == 0L

    override fun read(): Int {
        if (remaining == 0L) return -1
        val b = input.read()
        if (b < 0) throw IOException("Body ended early")
        remaining--
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (remaining == 0L) return -1
        if (len == 0) return 0
        val n = input.read(b, off, minOf(len.toLong(), remaining).toInt())
        if (n < 0) throw IOException("Body ended early")
        remaining -= n
        return n
    }
}

internal class ChunkedBody(private val input: InputStream) : BodyStream() {
    private var chunkRemaining = 0L
    private var done = false
    override val isFinished get() = done

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (done) return -1
        if (len == 0) return 0
        if (chunkRemaining == 0L) {
            chunkRemaining = readLine().substringBefore(';').trim().toLongOrNull(16)
                ?.takeIf { it >= 0 } ?: throw IOException("Bad chunk size")
            if (chunkRemaining == 0L) {
                while (readLine().isNotEmpty()) Unit // Trailers.
                done = true
                return -1
            }
        }
        val n = input.read(b, off, minOf(len.toLong(), chunkRemaining).toInt())
        if (n < 0) throw IOException("Body ended early")
        chunkRemaining -= n
        if (chunkRemaining == 0L && readLine().isNotEmpty()) throw IOException("Bad chunk end")
        return n
    }

    private fun readLine(): String {
        val line = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) throw IOException("Body ended early")
            if (c == '\n'.code) return line.toString().trimEnd('\r')
            if (line.length > 1024) throw IOException("Chunk line too long")
            line.append(c.toChar())
        }
    }
}
