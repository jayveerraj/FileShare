package com.jayveerraj.fileshare.net

import org.json.JSONObject
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID

/** Where a received file is written. Exactly one of [commit] or [abort] is called. */
interface ReceivedFile {
    val output: OutputStream
    fun commit()
    fun abort()
}

/** An offer from another device, waiting for the user to accept or decline it. */
class IncomingOffer(val sender: Device, val files: List<FileInfo>) {
    val totalSize: Long get() = files.sumOf { it.size }
}

interface ReceiveListener {
    fun onRegister(device: Device)

    /** Blocks until the user decides. Returns false to decline. */
    fun onOffer(offer: IncomingOffer): Boolean

    fun openFile(file: FileInfo): ReceivedFile

    /** [received] counts all bytes of the session so far. */
    fun onProgress(file: FileInfo, received: Long)

    fun onFileFinished(file: FileInfo, success: Boolean)

    fun onSessionEnded(cancelledBySender: Boolean)
}

/**
 * The receiving side of LocalSend protocol v2 (sections 3 and 4 of the protocol): `register`,
 * `prepare-upload`, `upload`, `cancel` and `info`. One session at a time, like the official app.
 */
class LocalSendServer(
    private val self: () -> DeviceInfo,
    private val listener: ReceiveListener,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private enum class Status { PENDING, IN_PROGRESS, DONE, FAILED }

    private class SessionFile(val info: FileInfo, val token: String) {
        var status = Status.PENDING
    }

    private class Session(val id: String, val senderIp: String) {
        var files: Map<String, SessionFile> = emptyMap()
        var active = false
        var received = 0L
        var lastActivity = 0L

        @Volatile
        var cancelled = false
    }

    private val lock = Object()
    private var session: Session? = null

    fun handle(request: HttpRequest): HttpResponse {
        val api = LocalSend.API
        return when {
            request.path == "$api/register" && request.method == "POST" -> register(request)
            request.path == "$api/prepare-upload" && request.method == "POST" -> prepareUpload(request)
            request.path == "$api/upload" && request.method == "POST" -> upload(request)
            request.path == "$api/cancel" && request.method == "POST" -> cancel(request)
            request.path == "$api/info" && request.method == "GET" -> HttpResponse.json(ownInfo())
            else -> HttpResponse.text(404, "Not found")
        }
    }

    /** Called when the user cancels the transfer on this device. */
    fun cancelCurrent() {
        val ended = synchronized(lock) {
            val current = session ?: return
            current.cancelled = true
            session = null
            current.active
        }
        if (ended) listener.onSessionEnded(cancelledBySender = false)
    }

    private fun ownInfo(): JSONObject = self().toJson().apply { remove("port"); remove("protocol") }

    private fun register(request: HttpRequest): HttpResponse {
        val json = readJson(request) ?: return HttpResponse.text(400, "Invalid body")
        val info = DeviceInfo.fromJson(json)
        if (provenFingerprint(request, info.fingerprint) && info.fingerprint != self().fingerprint) {
            listener.onRegister(Device(request.remoteIp, info.withProvenFingerprint(request)))
        }
        return HttpResponse.json(ownInfo())
    }

    private fun prepareUpload(request: HttpRequest): HttpResponse {
        val json = readJson(request) ?: return HttpResponse.text(400, "Invalid body")
        val (sender, files) = try {
            val info = DeviceInfo.fromJson(json.getJSONObject("info"))
            val filesJson = json.getJSONObject("files")
            info to filesJson.keys().asSequence().map { FileInfo.fromJson(filesJson.getJSONObject(it)) }.toList()
        } catch (e: Exception) {
            return HttpResponse.text(400, "Invalid body")
        }
        if (files.isEmpty() || files.size > MAX_FILES || files.map { it.id }.toSet().size != files.size) {
            return HttpResponse.text(400, "Invalid body")
        }
        if (!provenFingerprint(request, sender.fingerprint)) {
            return HttpResponse.text(403, "Fingerprint does not match the client certificate")
        }

        val pending = Session(UUID.randomUUID().toString(), request.remoteIp)
        synchronized(lock) {
            val current = session
            if (current != null && !(current.active && clock() - current.lastActivity > STALE_MS)) {
                return HttpResponse.text(409, "Blocked by another session")
            }
            if (current != null) current.cancelled = true
            session = pending
        }

        val accepted = try {
            listener.onOffer(IncomingOffer(Device(request.remoteIp, sender.withProvenFingerprint(request)), files))
        } catch (e: Exception) {
            false
        }
        synchronized(lock) {
            if (session !== pending || pending.cancelled) return HttpResponse.text(403, "Cancelled")
            if (!accepted) {
                session = null
                return HttpResponse.text(403, "Rejected")
            }
            pending.files = files.associate { it.id to SessionFile(it, UUID.randomUUID().toString()) }
            pending.active = true
            pending.lastActivity = clock()
        }
        return HttpResponse.json(JSONObject().apply {
            put("sessionId", pending.id)
            put("files", JSONObject().apply { pending.files.values.forEach { put(it.info.id, it.token) } })
        })
    }

    private fun upload(request: HttpRequest): HttpResponse {
        val sessionId = request.query["sessionId"]
        val fileId = request.query["fileId"]
        val token = request.query["token"]
        if (sessionId == null || fileId == null || token == null) return HttpResponse.text(400, "Missing parameters")

        val current: Session
        val file: SessionFile
        synchronized(lock) {
            current = session?.takeIf { it.active && it.id == sessionId && it.senderIp == request.remoteIp }
                ?: return HttpResponse.text(403, "Invalid token or IP address")
            file = current.files[fileId]?.takeIf { it.token == token && it.status == Status.PENDING }
                ?: return HttpResponse.text(403, "Invalid token or IP address")
            file.status = Status.IN_PROGRESS
            current.lastActivity = clock()
        }

        val result = receive(current, file, request)
        val sessionDone = synchronized(lock) {
            file.status = if (result.status == 200) Status.DONE else Status.FAILED
            current.lastActivity = clock()
            val done = session === current && current.files.values.all { it.status == Status.DONE || it.status == Status.FAILED }
            if (done) session = null
            done
        }
        listener.onFileFinished(file.info, result.status == 200)
        if (sessionDone) listener.onSessionEnded(cancelledBySender = false)
        return result
    }

    private fun receive(current: Session, file: SessionFile, request: HttpRequest): HttpResponse {
        val target = try {
            listener.openFile(file.info)
        } catch (e: Exception) {
            return HttpResponse.text(500, "Can't save the file")
        }
        val digest = file.info.sha256?.let { MessageDigest.getInstance("SHA-256") }
        val buffer = ByteArray(HttpServer.BUFFER_SIZE)
        var count = 0L
        var lastReport = 0L
        try {
            while (true) {
                if (current.cancelled) throw IOException("Cancelled")
                val n = request.body.read(buffer)
                if (n < 0) break
                count += n
                if (count > file.info.size) throw IOException("More data than announced")
                target.output.write(buffer, 0, n)
                digest?.update(buffer, 0, n)
                val total = synchronized(lock) {
                    current.received += n
                    current.lastActivity = clock()
                    current.received
                }
                if (count - lastReport >= PROGRESS_STEP || count == file.info.size) {
                    lastReport = count
                    listener.onProgress(file.info, total)
                }
            }
            if (count != file.info.size) throw IOException("Less data than announced")
            target.output.close()
        } catch (e: Exception) {
            runCatching { target.output.close() }
            target.abort()
            return HttpResponse.text(500, "Transfer failed")
        }
        if (digest != null && !digest.digest().toHex().equals(file.info.sha256, ignoreCase = true)) {
            target.abort()
            return HttpResponse.text(422, "Checksum mismatch")
        }
        return try {
            target.commit()
            HttpResponse(200)
        } catch (e: Exception) {
            target.abort()
            HttpResponse.text(500, "Can't save the file")
        }
    }

    private fun cancel(request: HttpRequest): HttpResponse {
        val sessionId = request.query["sessionId"]
        val ended = synchronized(lock) {
            val current = session
            if (current == null || current.senderIp != request.remoteIp || (sessionId != null && current.id != sessionId)) {
                return HttpResponse(200)
            }
            current.cancelled = true
            session = null
            true
        }
        if (ended) listener.onSessionEnded(cancelledBySender = true)
        return HttpResponse(200)
    }

    /** Over TLS with a client certificate, the claimed fingerprint must be the certificate's. */
    private fun provenFingerprint(request: HttpRequest, claimed: String) =
        request.clientFingerprint == null || request.clientFingerprint.equals(claimed, ignoreCase = true)

    private fun DeviceInfo.withProvenFingerprint(request: HttpRequest) =
        request.clientFingerprint?.let { copy(fingerprint = it) } ?: this

    private fun readJson(request: HttpRequest): JSONObject? = try {
        val bytes = request.body.readNBytesCompat(MAX_JSON)
        if (request.body.read() >= 0) null else JSONObject(String(bytes, Charsets.UTF_8))
    } catch (e: Exception) {
        null
    }

    companion object {
        private const val MAX_JSON = 4 * 1024 * 1024
        private const val MAX_FILES = 10_000
        private const val PROGRESS_STEP = 512 * 1024L

        /** An accepted session that hasn't moved for this long no longer blocks new senders. */
        private const val STALE_MS = 2 * 60 * 1000L
    }
}

internal fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (out.size() < max) {
        val n = read(buffer, 0, minOf(buffer.size, max - out.size()))
        if (n < 0) break
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}
