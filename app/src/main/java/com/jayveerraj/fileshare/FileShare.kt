package com.jayveerraj.fileshare

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network as AndroidNetwork
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.OpenableColumns
import android.provider.Settings
import com.jayveerraj.fileshare.net.Device
import com.jayveerraj.fileshare.net.DeviceInfo
import com.jayveerraj.fileshare.net.DeviceType
import com.jayveerraj.fileshare.net.Discovery
import com.jayveerraj.fileshare.net.FileInfo
import com.jayveerraj.fileshare.net.HttpServer
import com.jayveerraj.fileshare.net.Identity
import com.jayveerraj.fileshare.net.IncomingOffer
import com.jayveerraj.fileshare.net.LocalSend
import com.jayveerraj.fileshare.net.LocalSendClient
import com.jayveerraj.fileshare.net.LocalSendServer
import com.jayveerraj.fileshare.net.Network
import com.jayveerraj.fileshare.net.PreparedUpload
import com.jayveerraj.fileshare.net.ReceiveListener
import com.jayveerraj.fileshare.net.ReceivedFile
import com.jayveerraj.fileshare.net.SendException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.util.UUID

data class OutgoingFile(val uri: Uri, val name: String, val size: Long, val mimeType: String, val id: String = UUID.randomUUID().toString())

/** The browser link is on. [servedBytes] counts what browsers downloaded. */
data class WebStatus(val url: String, val servedBytes: Long = 0)

data class Transfer(
    val sending: Boolean,
    val peer: String,
    val phase: Phase,
    val fileCount: Int,
    val bytesTotal: Long,
    val fileName: String = "",
    val filesDone: Int = 0,
    val bytesDone: Long = 0,
    val bytesPerSecond: Long = 0,
    val error: String? = null,
) {
    enum class Phase { WAITING, TRANSFERRING, DONE, FAILED, CANCELLED, DECLINED }

    val isActive: Boolean get() = phase == Phase.WAITING || phase == Phase.TRANSFERRING
}

data class ServerStatus(
    val running: Boolean = false,
    val ips: List<String> = emptyList(),
    val port: Int = 0,
    val fingerprint: String = "",
    /** This app's traffic goes through a VPN. Android then drops incoming connections from the Wi-Fi network. */
    val vpn: Boolean = false,
)

class PendingOffer(val offer: IncomingOffer, internal val decision: CompletableDeferred<Boolean>)

/** The app's state and logic, shared by the activity and [TransferService]. */
object FileShare {
    private lateinit var app: Context
    // A failure in background work must never crash the app.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })

    val devices = MutableStateFlow<List<Device>>(emptyList())
    val status = MutableStateFlow(ServerStatus())
    val transfer = MutableStateFlow<Transfer?>(null)
    val offer = MutableStateFlow<PendingOffer?>(null)
    val outgoing = MutableStateFlow<List<OutgoingFile>>(emptyList())
    val alias = MutableStateFlow("")
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val web = MutableStateFlow<WebStatus?>(null)
    val hotspot = MutableStateFlow<HotspotStatus?>(null)

    /** True while the app's screen is open. The service only keeps running while this is true or a transfer runs. */
    val uiVisible = MutableStateFlow(false)

    private var browserLink: BrowserLink? = null
    private var browserFilesJob: Job? = null
    private var hotspotControl: Any? = null
    @Volatile private var hotspotIp: String? = null
    @Volatile private var addressesBeforeHotspot: Set<String> = emptySet()

    private var identity: Identity? = null
    private var client: LocalSendClient? = null
    private var server: HttpServer? = null
    private var localSend: LocalSendServer? = null
    private var discovery: Discovery? = null
    private var store: DownloadStore? = null
    private val networkCallbacks = ArrayList<ConnectivityManager.NetworkCallback>()
    private var startJob: Job? = null

    private var sendJob: Job? = null
    @Volatile private var sendCancelled = false
    @Volatile private var sendConnection: HttpURLConnection? = null
    @Volatile private var receiveCancelledHere = false
    private var receiveFailures = 0

    private val progress = ProgressMeter()

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        alias.value = prefs().getString(KEY_ALIAS, null) ?: defaultAlias()
    }

    // ---- Lifecycle (called by TransferService) ----

    @Synchronized
    fun start() {
        if (startJob != null) return
        startJob = scope.launch {
            try {
                val id = identity ?: Identity.loadOrCreate(File(app.filesDir, "identity.bin")).also { identity = it }
                val lsClient = LocalSendClient(id, ::selfInfo).also { client = it }
                store = DownloadStore(app)
                val lsServer = LocalSendServer(::selfInfo, receiver).also { localSend = it }
                val http = HttpServer(id.sslContext, lsServer::handle)
                val port = http.start(listOf(LocalSend.PORT) + (LocalSend.PORT + 1..LocalSend.PORT + 10) + 0)
                server = http
                status.value = ServerStatus(true, Network.localAddresses().map { it.ip }, port, id.fingerprint, vpnActive())
                discovery = Discovery(::selfInfo, lsClient, ::addDevice).also {
                    it.start()
                    it.announce()
                }
                watchNetwork()
                delay(SCAN_AFTER_MS)
                if (devices.value.isEmpty()) discovery?.scan()
            } catch (e: Exception) {
                messages.tryEmit(app.getString(R.string.error_start))
            }
        }
    }

    @Synchronized
    fun stop() {
        startJob?.cancel()
        startJob = null
        stopBrowserLink()
        stopHotspot()
        networkCallbacks.forEach { runCatching { connectivity().unregisterNetworkCallback(it) } }
        networkCallbacks.clear()
        discovery?.shutdown()
        discovery = null
        server?.stop()
        server = null
        localSend = null
        status.value = ServerStatus()
    }

    // ---- Devices ----

    fun refresh() {
        devices.value = emptyList()
        updateAddresses()
        discovery?.announce()
        scope.launch {
            delay(1000)
            discovery?.scan()
        }
    }

    fun pair(code: PairingCode) {
        val lsClient = client ?: return
        scope.launch {
            for (ip in code.ips) {
                val device = runCatching { lsClient.register(ip, code.port, https = true, expectedFingerprint = code.fingerprint) }.getOrNull()
                if (device != null) {
                    addDevice(device)
                    messages.tryEmit(app.getString(R.string.paired_with, device.info.alias))
                    return@launch
                }
            }
            messages.tryEmit(app.getString(R.string.pair_failed))
        }
    }

    fun pairingCode(): PairingCode? {
        val s = status.value
        if (!s.running || s.ips.isEmpty()) return null
        return PairingCode(s.ips, s.port, s.fingerprint)
    }

    fun rename(newAlias: String) {
        val clean = newAlias.trim().take(60).ifEmpty { defaultAlias() }
        prefs().edit().putString(KEY_ALIAS, clean).apply()
        alias.value = clean
        discovery?.announce()
    }

    private fun addDevice(device: Device) {
        devices.update { list -> (list.filterNot { it.key == device.key } + device).sortedBy { it.info.alias.lowercase() } }
    }

    // ---- Browser link ----

    fun startBrowserLink() {
        if (browserLink != null) return
        val receiverServer = localSend ?: run {
            messages.tryEmit(app.getString(R.string.error_start))
            return
        }
        scope.launch {
            val link = BrowserLink(app, receiverServer, { alias.value }, { outgoing.value }) { bytes ->
                web.update { it?.copy(servedBytes = it.servedBytes + bytes) }
            }
            try {
                link.start()
            } catch (e: Exception) {
                messages.tryEmit(app.getString(R.string.error_browser_link))
                return@launch
            }
            synchronized(this@FileShare) {
                if (browserLink != null) {
                    link.stop()
                    return@launch
                }
                browserLink = link
            }
            // Files added while the link is on are opened right away, like the first ones.
            browserFilesJob = scope.launch { outgoing.collect { link.syncFiles(it) } }
            web.value = WebStatus(link.url(linkAddress() ?: "0.0.0.0"))
        }
    }

    fun stopBrowserLink() {
        val link = synchronized(this) { browserLink.also { browserLink = null } } ?: return
        browserFilesJob?.cancel()
        browserFilesJob = null
        link.stop()
        web.value = null
    }

    /** The hotspot's address when it is on, as the other devices are on that network. */
    private fun linkAddress(): String? = hotspotIp ?: status.value.ips.firstOrNull()

    private fun updateLinkUrl() {
        val link = browserLink ?: return
        val ip = linkAddress() ?: return
        web.update { it?.copy(url = link.url(ip)) }
    }

    // ---- Hotspot ----

    /** The activity has checked permissions and, on Android 12 and older, that Location is on. */
    fun startHotspot() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            messages.tryEmit(app.getString(R.string.error_hotspot_version))
            return
        }
        val control = (hotspotControl as? Hotspot) ?: Hotspot(app, ::hotspotChanged) { reason ->
            // 3 and 4: ERROR_INCOMPATIBLE_MODE and ERROR_TETHERING_DISALLOWED, i.e. the normal hotspot is on.
            messages.tryEmit(app.getString(if (reason == 3 || reason == 4) R.string.error_hotspot_tethering else R.string.error_hotspot))
        }.also { hotspotControl = it }
        addressesBeforeHotspot = Network.localAddresses().map { it.ip }.toSet()
        control.start()
    }

    fun stopHotspot() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) (hotspotControl as? Hotspot)?.stop()
    }

    private fun hotspotChanged(value: HotspotStatus?) {
        val before = addressesBeforeHotspot
        hotspot.value = value
        if (value == null) hotspotIp = null
        scope.launch {
            if (value != null) {
                // The hotspot's interface comes up shortly after it starts.
                repeat(20) {
                    if (hotspotIp != null) return@repeat
                    delay(500)
                    hotspotIp = Network.localAddresses().map { it.ip }.firstOrNull { it !in before }
                }
            }
            updateAddresses()
            updateLinkUrl()
            discovery?.restart()
            discovery?.announce()
        }
    }

    // ---- Sending ----

    fun addFiles(uris: List<Uri>) {
        scope.launch {
            val resolved = uris.mapNotNull(::describe)
            if (resolved.size < uris.size) messages.tryEmit(app.getString(R.string.error_unreadable_files))
            outgoing.update { current -> (current + resolved).distinctBy { it.uri } }
        }
    }

    fun removeFile(file: OutgoingFile) = outgoing.update { it - file }

    fun clearFiles() {
        outgoing.value = emptyList()
    }

    fun send(device: Device) {
        val files = outgoing.value
        val lsClient = client ?: return
        if (files.isEmpty() || transfer.value?.isActive == true) return
        sendCancelled = false
        sendJob = scope.launch {
            val infos = files.map { FileInfo(UUID.randomUUID().toString(), it.name, it.size, it.mimeType) }
            // Opened up front: the read permission from "Share" can end when the screen is closed.
            val handles = files.map { runCatching { app.contentResolver.openFileDescriptor(it.uri, "r") }.getOrNull() }
            transfer.value = Transfer(true, device.info.alias, Transfer.Phase.WAITING, files.size, infos.sumOf { it.size })
            var prepared: PreparedUpload? = null
            try {
                val session = lsClient.prepareUpload(device, infos)
                prepared = session
                if (session == null) {
                    finish(Transfer.Phase.DONE)
                    return@launch
                }
                val accepted = infos.indices.filter { session.tokens.containsKey(infos[it].id) }
                val total = accepted.sumOf { infos[it].size }
                progress.reset()
                transfer.update { it?.copy(phase = Transfer.Phase.TRANSFERRING, fileCount = accepted.size, bytesTotal = total) }
                var done = 0L
                accepted.forEachIndexed { n, i ->
                    val info = infos[i]
                    openInput(files[i], handles[i]).use { input ->
                        lsClient.upload(device, session, info, input, { sendCancelled }, { sendConnection = it }) { sent ->
                            report(info.fileName, n, done + sent)
                        }
                    }
                    done += info.size
                    transfer.update { it?.copy(filesDone = n + 1, bytesDone = done) }
                }
                finish(Transfer.Phase.DONE)
                outgoing.value = emptyList()
            } catch (e: SendException) {
                val phase = when (e.reason) {
                    SendException.Reason.DECLINED -> Transfer.Phase.DECLINED
                    SendException.Reason.CANCELLED -> Transfer.Phase.CANCELLED
                    else -> Transfer.Phase.FAILED
                }
                if (sendCancelled) prepared?.let { lsClient.cancel(device, it.sessionId) }
                finish(phase, sendError(e))
            } catch (e: Exception) {
                if (sendCancelled) {
                    prepared?.let { lsClient.cancel(device, it.sessionId) }
                    finish(Transfer.Phase.CANCELLED)
                } else {
                    finish(Transfer.Phase.FAILED, app.getString(R.string.error_connection) + detail(e))
                }
            } finally {
                handles.forEach { runCatching { it?.close() } }
                sendConnection = null
            }
        }
    }

    private fun openInput(file: OutgoingFile, handle: ParcelFileDescriptor?): InputStream =
        handle?.let { ParcelFileDescriptor.AutoCloseInputStream(it) }
            ?: app.contentResolver.openInputStream(file.uri)
            ?: throw java.io.IOException("Can't open ${file.name}")

    private fun sendError(e: SendException) = when (e.reason) {
        SendException.Reason.DECLINED -> app.getString(R.string.error_declined)
        SendException.Reason.BUSY -> app.getString(R.string.error_busy)
        SendException.Reason.PIN_REQUIRED -> app.getString(R.string.error_pin)
        SendException.Reason.IDENTITY_MISMATCH -> app.getString(R.string.error_identity)
        SendException.Reason.CANCELLED -> e.message?.takeIf { it != e.reason.name }
        SendException.Reason.FAILED -> app.getString(R.string.error_connection) + detail(e)
    }

    /** The technical cause, in brackets, to help find out why a transfer failed. */
    private fun detail(e: Exception): String {
        val cause = generateSequence<Throwable>(e) { it.cause }.last()
        val text = cause.message?.takeIf { it.isNotBlank() && it != SendException.Reason.FAILED.name } ?: cause.javaClass.simpleName
        return " ($text)"
    }

    private fun describe(uri: Uri): OutgoingFile? = runCatching {
        val resolver = app.contentResolver
        var name: String? = null
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 && !c.isNull(it) }?.let { name = c.getString(it) }
                c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let { size = c.getLong(it) }
            }
        }
        if (size < 0) {
            size = resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        }
        if (size < 0) return null
        OutgoingFile(
            uri = uri,
            name = name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file",
            size = size,
            mimeType = resolver.getType(uri) ?: "application/octet-stream",
        )
    }.getOrNull()

    // ---- Receiving ----

    fun respond(pending: PendingOffer, accept: Boolean) {
        pending.decision.complete(accept)
    }

    private val receiver = object : ReceiveListener {
        override fun onRegister(device: Device) = addDevice(device)

        override fun onOffer(offer: IncomingOffer): Boolean {
            addDevice(offer.sender)
            if (!uiVisible.value || transfer.value?.isActive == true) return false
            val free = store?.freeSpace() ?: 0L
            if (offer.totalSize > free) {
                messages.tryEmit(app.getString(R.string.error_no_space, offer.sender.info.alias, Format.size(offer.totalSize), Format.size(free)))
                return false
            }
            val pending = PendingOffer(offer, CompletableDeferred())
            FileShare.offer.value = pending
            val accepted = runBlocking { withTimeoutOrNull(OFFER_TIMEOUT_MS) { pending.decision.await() } } ?: false
            FileShare.offer.compareAndSet(pending, null)
            if (accepted) {
                receiveCancelledHere = false
                receiveFailures = 0
                progress.reset()
                transfer.value = Transfer(false, offer.sender.info.alias, Transfer.Phase.TRANSFERRING, offer.files.size, offer.totalSize)
                watchReceive()
            }
            return accepted
        }

        override fun openFile(file: FileInfo): ReceivedFile = store!!.open(file)

        override fun onProgress(file: FileInfo, received: Long) {
            report(file.fileName, transfer.value?.filesDone ?: 0, received)
        }

        override fun onFileFinished(file: FileInfo, success: Boolean) {
            lastActivity = SystemClock.elapsedRealtime()
            if (!success) receiveFailures++
            transfer.update { if (it != null && !it.sending && it.isActive) it.copy(filesDone = it.filesDone + 1) else it }
        }

        override fun onSessionEnded(cancelledBySender: Boolean) {
            if (transfer.value?.let { !it.sending && it.isActive } != true) return
            when {
                receiveCancelledHere -> finish(Transfer.Phase.CANCELLED)
                cancelledBySender -> finish(Transfer.Phase.CANCELLED, app.getString(R.string.cancelled_by_sender))
                receiveFailures > 0 -> finish(Transfer.Phase.FAILED, app.resources.getQuantityString(R.plurals.error_some_failed, receiveFailures, receiveFailures))
                else -> finish(Transfer.Phase.DONE)
            }
        }
    }

    // ---- Transfer state ----

    fun cancelTransfer() {
        val current = transfer.value ?: return
        if (!current.isActive) return
        if (current.sending) {
            sendCancelled = true
            sendConnection?.let { connection -> scope.launch { runCatching { connection.disconnect() } } }
        } else {
            receiveCancelledHere = true
            localSend?.cancelCurrent()
        }
    }

    fun dismissTransfer() {
        if (transfer.value?.isActive == false) transfer.value = null
    }

    @Volatile private var lastActivity = 0L

    /** Ends a receive whose sender went away without cancelling (e.g. it left the Wi-Fi). */
    private fun watchReceive() {
        lastActivity = SystemClock.elapsedRealtime()
        scope.launch {
            while (transfer.value?.let { !it.sending && it.isActive } == true) {
                delay(5000)
                if (SystemClock.elapsedRealtime() - lastActivity > STALL_MS && transfer.value?.isActive == true) {
                    receiveCancelledHere = true
                    localSend?.cancelCurrent()
                    finish(Transfer.Phase.FAILED, app.getString(R.string.error_connection))
                }
            }
        }
    }

    private fun report(fileName: String, filesDone: Int, bytesDone: Long) {
        lastActivity = SystemClock.elapsedRealtime()
        val speed = progress.update(bytesDone) ?: return
        transfer.update {
            if (it == null || !it.isActive) it
            else it.copy(phase = Transfer.Phase.TRANSFERRING, fileName = fileName, filesDone = filesDone, bytesDone = bytesDone, bytesPerSecond = speed)
        }
    }

    private fun finish(phase: Transfer.Phase, error: String? = null) {
        transfer.update { it?.copy(phase = phase, error = error, bytesPerSecond = 0) }
    }

    // ---- Network ----

    private fun watchNetwork() {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: AndroidNetwork) = networkChanged()
            override fun onLost(network: AndroidNetwork) = networkChanged()
            override fun onLinkPropertiesChanged(network: AndroidNetwork, linkProperties: LinkProperties) = networkChanged()
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()
        runCatching {
            connectivity().registerNetworkCallback(request, callback)
            networkCallbacks += callback
        }
        // The default network changes when a VPN starts, stops or excludes this app.
        val defaultCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: AndroidNetwork) = networkChanged()
            override fun onCapabilitiesChanged(network: AndroidNetwork, capabilities: NetworkCapabilities) = networkChanged()
        }
        runCatching {
            connectivity().registerDefaultNetworkCallback(defaultCallback)
            networkCallbacks += defaultCallback
        }
    }

    private var networkJob: Job? = null

    private fun networkChanged() {
        networkJob?.cancel()
        networkJob = scope.launch {
            delay(1500)
            val before = status.value.ips
            updateAddresses()
            if (status.value.ips != before) {
                discovery?.restart()
                discovery?.announce()
            }
        }
    }

    /** Called when the screen is shown, as the network may have changed meanwhile. */
    fun recheckNetwork() {
        scope.launch { updateAddresses() }
    }

    private fun updateAddresses() {
        val vpn = vpnActive()
        status.update { if (it.running) it.copy(ips = Network.localAddresses().map { a -> a.ip }, vpn = vpn) else it }
        updateLinkUrl()
    }

    private fun vpnActive(): Boolean = runCatching {
        val cm = connectivity()
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }.getOrDefault(false)

    // ---- Helpers ----

    private fun selfInfo() = DeviceInfo(
        alias = alias.value,
        fingerprint = identity?.fingerprint ?: "",
        deviceModel = Build.MANUFACTURER.replaceFirstChar { it.uppercase() },
        deviceType = DeviceType.MOBILE,
        port = server?.port?.takeIf { it > 0 } ?: LocalSend.PORT,
        https = true,
    )

    private fun defaultAlias(): String {
        val name = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
            runCatching { Settings.Global.getString(app.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
        } else {
            null
        }
        return name?.takeIf { it.isNotBlank() } ?: Build.MODEL
    }

    private fun prefs() = app.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private fun connectivity() = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private const val KEY_ALIAS = "alias"
    private const val SCAN_AFTER_MS = 3000L
    private const val OFFER_TIMEOUT_MS = 100_000L
    private const val STALL_MS = 90_000L
}

/** Throttles progress updates and measures speed over the last few seconds. */
internal class ProgressMeter(private val clock: () -> Long = SystemClock::elapsedRealtime) {
    private var lastUpdate = 0L
    private var sampleTime = 0L
    private var sampleBytes = 0L
    private var speed = 0L

    fun reset() {
        lastUpdate = 0L
        sampleTime = clock()
        sampleBytes = 0L
        speed = 0L
    }

    /** Returns the current speed in bytes per second, or null if it's too soon for another update. */
    @Synchronized
    fun update(bytes: Long): Long? {
        val now = clock()
        if (now - lastUpdate < 200) return null
        lastUpdate = now
        val elapsed = now - sampleTime
        if (elapsed >= 1000) {
            val current = (bytes - sampleBytes) * 1000 / elapsed
            speed = if (speed == 0L) current else (speed * 2 + current) / 3
            sampleTime = now
            sampleBytes = bytes
        }
        return speed
    }
}
