package com.jayveerraj.fileshare.net

import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

/** Why a send failed, in terms the UI can explain. */
class SendException(val reason: Reason, message: String? = null) : IOException(message ?: reason.name) {
    enum class Reason { DECLINED, BUSY, PIN_REQUIRED, IDENTITY_MISMATCH, CANCELLED, FAILED }
}

class PreparedUpload(val sessionId: String, val tokens: Map<String, String>)

/** The sending side of LocalSend protocol v2. */
class LocalSendClient(private val identity: Identity, private val self: () -> DeviceInfo) {

    /** Registers with a device (a reply to its announcement, or a scan). Returns what it says about itself. */
    fun register(ip: String, port: Int, https: Boolean, expectedFingerprint: String?, timeoutMs: Int = 3000): Device {
        val connection = open(ip, port, https, "/register", emptyMap(), timeoutMs, timeoutMs)
        try {
            val actual = postJson(connection, self().toJson(), expectedFingerprint)
            if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}")
            val info = DeviceInfo.fromJson(readJson(connection), DeviceInfo(alias = "", fingerprint = "", port = port, https = https))
            // Over HTTPS the certificate is the identity, whatever the JSON says.
            return Device(ip, if (actual != null) info.copy(fingerprint = actual, port = port, https = true) else info.copy(port = port, https = false))
        } finally {
            connection.disconnect()
        }
    }

    /** Asks the receiver to accept [files]. Blocks while the person on the other side decides. */
    fun prepareUpload(device: Device, files: List<FileInfo>): PreparedUpload? {
        val connection = open(device, "/prepare-upload", emptyMap(), connectTimeoutMs = 5000, readTimeoutMs = DECISION_TIMEOUT_MS)
        try {
            postJson(connection, prepareUploadJson(self(), files), device.pinnedFingerprint())
            when (val code = connection.responseCode) {
                200 -> {
                    val json = readJson(connection)
                    val tokens = json.getJSONObject("files")
                    return PreparedUpload(
                        sessionId = json.getString("sessionId"),
                        tokens = tokens.keys().asSequence().associateWith { tokens.getString(it) },
                    )
                }
                204 -> return null
                401 -> throw SendException(SendException.Reason.PIN_REQUIRED)
                403 -> throw SendException(SendException.Reason.DECLINED)
                409 -> throw SendException(SendException.Reason.BUSY)
                else -> throw SendException(SendException.Reason.FAILED, "HTTP $code")
            }
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Streams one file. [onProgress] gets the bytes sent so far. [isCancelled] is checked between
     * buffers, and [onConnection] lets the caller abort a blocked write by disconnecting.
     */
    fun upload(
        device: Device,
        upload: PreparedUpload,
        file: FileInfo,
        input: InputStream,
        isCancelled: () -> Boolean,
        onConnection: (HttpURLConnection?) -> Unit = {},
        onProgress: (Long) -> Unit,
    ) {
        val token = upload.tokens[file.id] ?: throw SendException(SendException.Reason.FAILED, "No token")
        val query = mapOf("sessionId" to upload.sessionId, "fileId" to file.id, "token" to token)
        val connection = open(device, "/upload", query, connectTimeoutMs = 5000, readTimeoutMs = 60_000)
        onConnection(connection)
        try {
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(file.size)
            connection.setRequestProperty("Content-Type", "application/octet-stream")
            connectPinned(connection, device.pinnedFingerprint())
            val buffer = ByteArray(HttpServer.BUFFER_SIZE)
            var sent = 0L
            try {
                connection.outputStream.use { out ->
                    while (sent < file.size) {
                        if (isCancelled()) throw SendException(SendException.Reason.CANCELLED)
                        val n = input.read(buffer, 0, minOf(buffer.size.toLong(), file.size - sent).toInt())
                        if (n < 0) throw IOException("The file is shorter than its size")
                        out.write(buffer, 0, n)
                        sent += n
                        onProgress(sent)
                    }
                }
            } catch (e: IOException) {
                if (isCancelled()) throw SendException(SendException.Reason.CANCELLED)
                // The receiver may have answered early (e.g. cancelled on its side).
                val code = runCatching { connection.responseCode }.getOrNull()
                if (code == 403) throw SendException(SendException.Reason.CANCELLED, "Cancelled by the receiver")
                throw e
            }
            when (val code = connection.responseCode) {
                200, 204 -> Unit
                403 -> throw SendException(SendException.Reason.CANCELLED, "Cancelled by the receiver")
                422 -> throw SendException(SendException.Reason.FAILED, "Checksum mismatch")
                else -> throw SendException(SendException.Reason.FAILED, "HTTP $code")
            }
        } finally {
            onConnection(null)
            connection.disconnect()
        }
    }

    fun cancel(device: Device, sessionId: String) {
        runCatching {
            val connection = open(device, "/cancel", mapOf("sessionId" to sessionId), 3000, 3000)
            try {
                postJson(connection, null, device.pinnedFingerprint())
                connection.responseCode
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun Device.pinnedFingerprint() = if (info.https) info.fingerprint.takeIf { it.isNotEmpty() } else null

    private fun open(device: Device, endpoint: String, query: Map<String, String>, connectTimeoutMs: Int, readTimeoutMs: Int) =
        open(device.ip, device.info.port, device.info.https, endpoint, query, connectTimeoutMs, readTimeoutMs)

    private fun open(
        ip: String,
        port: Int,
        https: Boolean,
        endpoint: String,
        query: Map<String, String>,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): HttpURLConnection {
        val host = if (ip.contains(':')) "[$ip]" else ip
        val queryString = if (query.isEmpty()) "" else query.entries.joinToString("&", "?") {
            URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
        }
        val url = URL("${if (https) "https" else "http"}://$host:$port${LocalSend.API}$endpoint$queryString")
        val connection = url.openConnection() as HttpURLConnection
        if (connection is HttpsURLConnection) {
            connection.sslSocketFactory = identity.sslContext.socketFactory
            // Peers have self-signed certificates without host names; the fingerprint is checked instead.
            connection.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
        }
        connection.requestMethod = "POST"
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.useCaches = false
        return connection
    }

    /** Connects and checks the server certificate before anything is sent. Returns its fingerprint (HTTPS only). */
    private fun connectPinned(connection: HttpURLConnection, expected: String?): String? {
        connection.connect()
        if (connection !is HttpsURLConnection) return null
        val actual = connection.serverCertificates.firstOrNull()?.let(Identity::fingerprintOf)
            ?: throw SendException(SendException.Reason.IDENTITY_MISMATCH)
        if (expected != null && !expected.equals(actual, ignoreCase = true)) {
            connection.disconnect()
            throw SendException(SendException.Reason.IDENTITY_MISMATCH)
        }
        return actual
    }

    /** Request properties must be set before connecting, so this connects, pins and then sends. */
    private fun postJson(connection: HttpURLConnection, json: JSONObject?, expectedFingerprint: String?): String? {
        val body = json?.toString()?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        connection.setFixedLengthStreamingMode(body.size)
        val fingerprint = connectPinned(connection, expectedFingerprint)
        connection.outputStream.use { it.write(body) }
        return fingerprint
    }

    private fun readJson(connection: HttpURLConnection): JSONObject =
        connection.inputStream.use { JSONObject(String(it.readNBytesCompat(1024 * 1024), Charsets.UTF_8)) }

    companion object {
        /** How long a receiver has to accept or decline. */
        const val DECISION_TIMEOUT_MS = 2 * 60 * 1000
    }
}
