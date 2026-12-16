package com.jayveerraj.fileshare

import com.jayveerraj.fileshare.net.ByteRange
import com.jayveerraj.fileshare.net.ChunkedBody
import com.jayveerraj.fileshare.net.Device
import com.jayveerraj.fileshare.net.DeviceInfo
import com.jayveerraj.fileshare.net.FileInfo
import com.jayveerraj.fileshare.net.HttpServer
import com.jayveerraj.fileshare.net.Identity
import com.jayveerraj.fileshare.net.IncomingOffer
import com.jayveerraj.fileshare.net.LocalAddress
import com.jayveerraj.fileshare.net.LocalSendClient
import com.jayveerraj.fileshare.net.LocalSendServer
import com.jayveerraj.fileshare.net.Network
import com.jayveerraj.fileshare.net.ReceiveListener
import com.jayveerraj.fileshare.net.ReceivedFile
import com.jayveerraj.fileshare.net.SendException
import com.jayveerraj.fileshare.net.SharedFile
import com.jayveerraj.fileshare.net.WebShare
import com.jayveerraj.fileshare.net.toHex
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URL
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Collections
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FileShareTest {
    private val servers = ArrayList<HttpServer>()

    @AfterTest
    fun stopServers() = servers.forEach { it.stop() }

    // ---- Identity ----

    @Test
    fun certificateIsAValidSelfSignedV3Certificate() {
        val identity = Identity.generate()
        val cert = identity.certificate
        assertEquals(3, cert.version)
        cert.verify(cert.publicKey)
        cert.checkValidity()
        assertEquals("SHA256withRSA", cert.sigAlgName)
        assertTrue(Regex("^[0-9A-F]{64}$").matches(identity.fingerprint))
        val expected = MessageDigest.getInstance("SHA-256").digest(cert.encoded).toHex()
        assertEquals(expected, identity.fingerprint)
    }

    @Test
    fun identitySurvivesSaveAndLoad() {
        val file = File.createTempFile("identity", ".bin")
        try {
            val identity = Identity.generate()
            identity.save(file)
            val loaded = Identity.loadOrCreate(file)
            assertEquals(identity.fingerprint, loaded.fingerprint)
            assertContentEquals(identity.privateKey.encoded, loaded.privateKey.encoded)
        } finally {
            file.delete()
        }
    }

    // ---- LocalSend over TLS, end to end ----

    private class Receiver(var accept: Boolean = true) : ReceiveListener {
        val registered = Collections.synchronizedList(ArrayList<Device>())
        val offers = Collections.synchronizedList(ArrayList<IncomingOffer>())
        val saved = Collections.synchronizedMap(HashMap<String, ByteArray>())
        val aborted = Collections.synchronizedList(ArrayList<String>())
        @Volatile var ended = 0

        override fun onRegister(device: Device) {
            registered += device
        }

        override fun onOffer(offer: IncomingOffer): Boolean {
            offers += offer
            return accept
        }

        override fun openFile(file: FileInfo): ReceivedFile {
            val buffer = ByteArrayOutputStream()
            return object : ReceivedFile {
                override val output: OutputStream = buffer
                override fun commit() {
                    saved[file.fileName] = buffer.toByteArray()
                }
                override fun abort() {
                    aborted += file.fileName
                }
            }
        }

        override fun onProgress(file: FileInfo, received: Long) = Unit
        override fun onFileFinished(file: FileInfo, success: Boolean) = Unit
        override fun onSessionEnded(cancelledBySender: Boolean) {
            ended++
        }
    }

    private fun startReceiver(identity: Identity, receiver: Receiver): Int {
        val info = DeviceInfo(alias = "Receiver", fingerprint = identity.fingerprint)
        val localSend = LocalSendServer({ info }, receiver)
        val server = HttpServer(identity.sslContext, localSend::handle)
        servers += server
        return server.start(listOf(0))
    }

    private fun clientFor(identity: Identity, port: Int = 53317, claimedFingerprint: String = identity.fingerprint) =
        LocalSendClient(identity) { DeviceInfo(alias = "Sender", fingerprint = claimedFingerprint, port = port) }

    @Test
    fun registerProvesBothIdentities() {
        val receiverId = Identity.generate()
        val senderId = Identity.generate()
        val receiver = Receiver()
        val port = startReceiver(receiverId, receiver)

        val device = clientFor(senderId).register("127.0.0.1", port, https = true, expectedFingerprint = receiverId.fingerprint)

        assertEquals("Receiver", device.info.alias)
        assertEquals(receiverId.fingerprint, device.info.fingerprint)
        // The receiver learnt the sender's fingerprint from its client certificate.
        assertEquals(senderId.fingerprint, receiver.registered.single().info.fingerprint)
    }

    @Test
    fun clientCertificateIsSentWhenTheServerOnlyAcceptsItsOwnIssuer() {
        // Like a LocalSend server: a client certificate is required, and the only issuer hinted is its own.
        val receiverId = Identity.generate()
        val senderId = Identity.generate()
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers() = arrayOf(receiverId.certificate)
        }
        val context = SSLContext.getInstance("TLS").apply { init(arrayOf(receiverId.keyManager), arrayOf(trust), null) }
        val receiver = Receiver()
        val localSend = LocalSendServer({ DeviceInfo("Receiver", receiverId.fingerprint) }, receiver)
        val server = HttpServer(context, localSend::handle, requireClientCertificate = true)
        servers += server
        val port = server.start(listOf(0))

        clientFor(senderId).register("127.0.0.1", port, https = true, expectedFingerprint = receiverId.fingerprint)

        assertEquals(senderId.fingerprint, receiver.registered.single().info.fingerprint)
    }

    @Test
    fun sendsFilesAndChecksTheirContent() {
        val receiverId = Identity.generate()
        val receiver = Receiver()
        val port = startReceiver(receiverId, receiver)
        val client = clientFor(Identity.generate())
        val device = client.register("127.0.0.1", port, https = true, expectedFingerprint = receiverId.fingerprint)

        val big = Random(1).nextBytes(3 * 1024 * 1024 + 17)
        val small = "hello".toByteArray()
        val files = listOf(
            FileInfo("1", "movie.mkv", big.size.toLong(), "video/x-matroska"),
            FileInfo("2", "note.txt", small.size.toLong(), "text/plain", MessageDigest.getInstance("SHA-256").digest(small).toHex()),
        )
        val prepared = client.prepareUpload(device, files)!!
        assertEquals(setOf("1", "2"), prepared.tokens.keys)
        var lastProgress = 0L
        client.upload(device, prepared, files[0], big.inputStream(), { false }) { lastProgress = it }
        client.upload(device, prepared, files[1], small.inputStream(), { false }) {}

        assertEquals(big.size.toLong(), lastProgress)
        assertContentEquals(big, receiver.saved["movie.mkv"])
        assertContentEquals(small, receiver.saved["note.txt"])
        assertEquals(1, receiver.ended)
    }

    @Test
    fun rejectsAChecksumMismatch() {
        val receiverId = Identity.generate()
        val receiver = Receiver()
        val port = startReceiver(receiverId, receiver)
        val client = clientFor(Identity.generate())
        val device = client.register("127.0.0.1", port, true, receiverId.fingerprint)
        val file = FileInfo("1", "a.bin", 4, "application/octet-stream", "00".repeat(32))
        val prepared = client.prepareUpload(device, listOf(file))!!

        assertFailsWith<SendException> { client.upload(device, prepared, file, byteArrayOf(1, 2, 3, 4).inputStream(), { false }) {} }
        assertEquals(listOf("a.bin"), receiver.aborted)
        assertNull(receiver.saved["a.bin"])
    }

    @Test
    fun declinedOfferIsReported() {
        val receiverId = Identity.generate()
        val port = startReceiver(receiverId, Receiver(accept = false))
        val client = clientFor(Identity.generate())
        val device = client.register("127.0.0.1", port, true, receiverId.fingerprint)

        val error = assertFailsWith<SendException> { client.prepareUpload(device, listOf(FileInfo("1", "a", 1, "x/y"))) }
        assertEquals(SendException.Reason.DECLINED, error.reason)
    }

    @Test
    fun wrongServerCertificateIsRefusedBeforeSending() {
        val receiver = Receiver()
        val port = startReceiver(Identity.generate(), receiver)
        val client = clientFor(Identity.generate())

        val error = assertFailsWith<SendException> {
            client.register("127.0.0.1", port, true, expectedFingerprint = Identity.generate().fingerprint)
        }
        assertEquals(SendException.Reason.IDENTITY_MISMATCH, error.reason)
        assertTrue(receiver.registered.isEmpty())
    }

    @Test
    fun senderCannotClaimSomeoneElsesFingerprint() {
        val receiverId = Identity.generate()
        val receiver = Receiver()
        val port = startReceiver(receiverId, receiver)
        val impostor = clientFor(Identity.generate(), claimedFingerprint = Identity.generate().fingerprint)
        val device = Device("127.0.0.1", DeviceInfo("Receiver", receiverId.fingerprint, port = port))

        val error = assertFailsWith<SendException> { impostor.prepareUpload(device, listOf(FileInfo("1", "a", 1, "x/y"))) }
        assertEquals(SendException.Reason.DECLINED, error.reason)
        assertTrue(receiver.offers.isEmpty())
    }

    @Test
    fun secondSenderIsBlockedWhileASessionIsActive() {
        val receiverId = Identity.generate()
        val port = startReceiver(receiverId, Receiver())
        val first = clientFor(Identity.generate())
        val device = first.register("127.0.0.1", port, true, receiverId.fingerprint)
        first.prepareUpload(device, listOf(FileInfo("1", "a", 1, "x/y")))

        val error = assertFailsWith<SendException> {
            clientFor(Identity.generate()).prepareUpload(device, listOf(FileInfo("1", "b", 1, "x/y")))
        }
        assertEquals(SendException.Reason.BUSY, error.reason)
    }

    // ---- Browser link ----

    private class MemoryFile(override val id: String, override val name: String, val data: ByteArray) : SharedFile {
        override val size = data.size.toLong()
        override val mimeType = "video/mp4"
        override fun open(offset: Long) = data.inputStream().apply { skip(offset) }
    }

    private fun startWebShare(files: List<SharedFile>, receiver: Receiver = Receiver()): Int {
        val identity = Identity.generate()
        val localSend = LocalSendServer({ DeviceInfo("Phone", identity.fingerprint) }, receiver)
        val server = HttpServer(null, WebShare("secret", { "My <Phone>" }, { files }, localSend)::handle)
        servers += server
        return server.start(listOf(0))
    }

    private fun get(url: String, configure: HttpURLConnection.() -> Unit = {}): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply(configure)

    @Test
    fun rangesAreParsedLikeBrowsersSendThem() {
        assertEquals(ByteRange.Full, ByteRange.parse(null, 100))
        assertEquals(ByteRange.Part(10, 99), ByteRange.parse("bytes=10-", 100))
        assertEquals(ByteRange.Part(10, 19), ByteRange.parse("bytes=10-19", 100))
        assertEquals(ByteRange.Part(90, 99), ByteRange.parse("bytes=-10", 100))
        assertEquals(ByteRange.Part(0, 99), ByteRange.parse("bytes=0-1000", 100))
        assertEquals(ByteRange.Unsatisfiable, ByteRange.parse("bytes=100-", 100))
        assertEquals(ByteRange.Full, ByteRange.parse("bytes=0-1,5-6", 100))
        assertEquals(ByteRange.Full, ByteRange.parse("items=1-2", 100))
    }

    @Test
    fun browserLinkNeedsTheTokenAndEscapesNames() {
        val port = startWebShare(listOf(MemoryFile("a1", "<b>movie</b>.mp4", ByteArray(10))))
        assertEquals(403, get("http://127.0.0.1:$port/").responseCode)
        assertEquals(403, get("http://127.0.0.1:$port/?k=wrong").responseCode)
        val page = get("http://127.0.0.1:$port/?k=secret").inputStream.use { String(it.readBytes()) }
        assertTrue("&lt;b&gt;movie&lt;/b&gt;.mp4" in page)
        assertTrue("<b>movie" !in page)
        assertTrue("My &lt;Phone&gt;" in page)
        assertEquals(403, get("http://127.0.0.1:$port/d/a1/x?k=wrong").responseCode)
    }

    @Test
    fun browserDownloadsSupportRangesAndHead() {
        val data = Random(2).nextBytes(100_000)
        val port = startWebShare(listOf(MemoryFile("a1", "Film é.mp4", data)))
        val base = "http://127.0.0.1:$port/d/a1/Film?k=secret"

        val full = get(base)
        assertEquals(200, full.responseCode)
        assertEquals("bytes", full.getHeaderField("Accept-Ranges"))
        assertEquals("attachment; filename=\"Film _.mp4\"; filename*=UTF-8''Film%20%C3%A9.mp4", full.getHeaderField("Content-Disposition"))
        assertContentEquals(data, full.inputStream.use { it.readBytes() })

        val part = get(base) { setRequestProperty("Range", "bytes=1000-1999") }
        assertEquals(206, part.responseCode)
        assertEquals("bytes 1000-1999/100000", part.getHeaderField("Content-Range"))
        assertContentEquals(data.copyOfRange(1000, 2000), part.inputStream.use { it.readBytes() })

        val head = get(base) { requestMethod = "HEAD" }
        assertEquals(200, head.responseCode)
        assertEquals(100_000L, head.contentLengthLong)

        assertEquals(416, get(base) { setRequestProperty("Range", "bytes=200000-") }.responseCode)
    }

    @Test
    fun browserUploadsGoThroughTheAcceptPrompt() {
        val receiver = Receiver()
        val port = startWebShare(emptyList(), receiver)
        val body = """{"info":{"alias":"Browser (iPhone)","version":"2.1","deviceType":"web","fingerprint":"x1","port":0,"protocol":"http"},
            "files":{"f0":{"id":"f0","fileName":"photo.jpg","size":5,"fileType":"image/jpeg"}}}""".toByteArray()
        val prepare = get("http://127.0.0.1:$port/api/localsend/v2/prepare-upload?k=secret") {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
        prepare.outputStream.use { it.write(body) }
        assertEquals(200, prepare.responseCode)
        val json = org.json.JSONObject(prepare.inputStream.use { String(it.readBytes()) })
        assertEquals("Browser (iPhone)", receiver.offers.single().sender.info.alias)

        val token = json.getJSONObject("files").getString("f0")
        val upload = get("http://127.0.0.1:$port/api/localsend/v2/upload?k=secret&sessionId=${json.getString("sessionId")}&fileId=f0&token=$token") {
            requestMethod = "POST"
            doOutput = true
        }
        upload.outputStream.use { it.write("hello".toByteArray()) }
        assertEquals(200, upload.responseCode)
        assertContentEquals("hello".toByteArray(), receiver.saved["photo.jpg"])

        // Other LocalSend routes aren't reachable through the browser link.
        assertEquals(404, get("http://127.0.0.1:$port/api/localsend/v2/info?k=secret").responseCode)
    }

    @Test
    fun wifiQrCodeEscapesSpecialCharacters() {
        assertEquals("WIFI:T:WPA;S:My\\;Net;P:pa\\:ss\\\\;;", WifiQr.encode("My;Net", "pa:ss\\"))
        assertEquals("WIFI:T:nopass;S:Open;;", WifiQr.encode("Open", null))
    }

    // ---- HTTP details ----

    @Test
    fun chunkedBodyIsDecoded() {
        val raw = "5\r\nhello\r\n6;ext=1\r\n world\r\n0\r\nTrailer: x\r\n\r\nNEXT".toByteArray()
        val input = raw.inputStream()
        val body = ChunkedBody(input)
        assertEquals("hello world", String(body.readBytes()))
        assertTrue(body.isFinished)
        assertEquals("NEXT", String(input.readBytes()))
    }

    @Test
    fun queryIsDecoded() {
        assertEquals(mapOf("sessionId" to "a b", "fileId" to "x&y", "token" to ""), HttpServer.parseQuery("sessionId=a+b&fileId=x%26y&token"))
    }

    @Test
    fun subnetHostsCoverTheSlash24ExceptThisDevice() {
        val address = LocalAddress(InetAddress.getByName("192.168.1.20") as Inet4Address, 16, "wlan0")
        val hosts = Network.subnetHosts(address)
        assertEquals(253, hosts.size)
        assertEquals("192.168.1.1", hosts.first())
        assertEquals("192.168.1.254", hosts.last())
        assertTrue("192.168.1.20" !in hosts)
    }

    // ---- File names, pairing and formatting ----

    @Test
    fun fileNamesCannotLeaveTheTargetFolder() {
        assertEquals(SafePath(listOf("etc"), "passwd"), FileNames.sanitize("../../etc/passwd"))
        assertEquals(SafePath(listOf("Photos", "2024"), "a.jpg"), FileNames.sanitize("Photos/2024/a.jpg"))
        assertEquals(SafePath(listOf("C_"), "x_y.txt"), FileNames.sanitize("C:\\x?y.txt"))
        assertEquals(SafePath(emptyList(), "file"), FileNames.sanitize("/../."))
        val long = FileNames.sanitize("a".repeat(300) + ".mkv").name
        assertEquals(120, long.length)
        assertTrue(long.endsWith(".mkv"))
        assertEquals("movie (2).mkv", FileNames.numbered("movie.mkv", 2))
    }

    @Test
    fun pairingCodeRoundTrips() {
        val fingerprint = "AB".repeat(32)
        val code = PairingCode(listOf("192.168.1.5", "10.0.0.2"), 53317, fingerprint)
        assertEquals(code, PairingCode.parse(code.encode()))
        assertEquals(code, PairingCode.parse(code.encode().replace(fingerprint, fingerprint.lowercase())))
        assertNull(PairingCode.parse("https://example.com"))
        assertNull(PairingCode.parse("fileshare://pair?ip=999.1.1.1&port=53317&fp=$fingerprint"))
        assertNull(PairingCode.parse("fileshare://pair?ip=192.168.1.5&port=53317&fp=short"))
    }

    @Test
    fun sizesAndDurationsAreReadable() {
        assertEquals("512 B", Format.size(512))
        assertEquals("1.5 KB", Format.size(1536))
        assertEquals("5.0 GB", Format.size(5L * 1024 * 1024 * 1024))
        assertEquals("1 min 15 s", Format.duration(75))
        assertEquals("1 h 1 min", Format.duration(3700))
    }
}
