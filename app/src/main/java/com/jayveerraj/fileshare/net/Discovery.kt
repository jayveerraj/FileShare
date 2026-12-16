package com.jayveerraj.fileshare.net

import org.json.JSONObject
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Finds other LocalSend-compatible devices (protocol section 3): UDP multicast announcements, and
 * as a fallback for networks that block multicast, a `register` request to every address of the subnet.
 */
class Discovery(
    private val self: () -> DeviceInfo,
    private val client: LocalSendClient,
    private val onFound: (Device) -> Unit,
) {
    private var socket: MulticastSocket? = null
    private var listener: Thread? = null
    private val workers: ExecutorService = Executors.newFixedThreadPool(SCAN_THREADS) { r ->
        Thread(r, "discovery").apply { isDaemon = true }
    }
    private val group = InetAddress.getByName(LocalSend.MULTICAST_GROUP)

    @Synchronized
    fun start() {
        if (socket != null) return
        val multicast = try {
            MulticastSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(LocalSend.PORT))
                timeToLive = 4
            }
        } catch (e: Exception) {
            return
        }
        for (iface in multicastInterfaces()) {
            runCatching { multicast.joinGroup(InetSocketAddress(group, LocalSend.PORT), iface) }
        }
        socket = multicast
        listener = Thread({ listen(multicast) }, "multicast").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    fun stop() {
        socket?.close()
        socket = null
        listener = null
    }

    /** Restarts the multicast listener, e.g. after joining a different Wi-Fi network. */
    fun restart() {
        stop()
        start()
    }

    /** Tells everyone on the network that this device is here; they answer with `register`. */
    fun announce() {
        val data = self().toJson(announce = true).toString().toByteArray(Charsets.UTF_8)
        submit {
            try {
                for (delay in listOf(0L, 500L, 2000L)) {
                    Thread.sleep(delay)
                    send(data)
                }
            } catch (e: InterruptedException) {
                // Discovery was shut down.
            }
        }
    }

    /** Asks every address of the local subnets directly. */
    fun scan() {
        for (address in Network.localAddresses()) {
            for (host in Network.subnetHosts(address)) {
                submit {
                    runCatching { client.register(host, LocalSend.PORT, https = true, expectedFingerprint = null, timeoutMs = 1500) }
                        .onSuccess(::found)
                }
            }
        }
    }

    fun shutdown() {
        stop()
        workers.shutdownNow()
        runCatching { workers.awaitTermination(1, TimeUnit.SECONDS) }
    }

    private fun listen(multicast: MulticastSocket) {
        val buffer = ByteArray(64 * 1024)
        while (!multicast.isClosed) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                multicast.receive(packet)
            } catch (e: Exception) {
                break
            }
            val ip = packet.address?.hostAddress ?: continue
            val json = runCatching { JSONObject(String(packet.data, packet.offset, packet.length, Charsets.UTF_8)) }.getOrNull() ?: continue
            val info = runCatching { DeviceInfo.fromJson(json) }.getOrNull() ?: continue
            if (info.fingerprint.isEmpty() || info.fingerprint.equals(self().fingerprint, ignoreCase = true)) continue
            val device = Device(ip, info)
            found(device)
            if (json.optBoolean("announce", false)) {
                submit { answer(device) }
            }
        }
    }

    /** Answers an announcement with `register`, or with a multicast message if that fails. */
    private fun answer(device: Device) {
        val registered = runCatching {
            client.register(device.ip, device.info.port, device.info.https, device.info.fingerprint.takeIf { device.info.https })
        }
        registered.onSuccess(::found)
        if (registered.isFailure) {
            send(self().toJson(announce = false).toString().toByteArray(Charsets.UTF_8))
        }
    }

    private fun found(device: Device) {
        if (device.info.fingerprint.equals(self().fingerprint, ignoreCase = true)) return
        onFound(device)
    }

    /** Work submitted after [shutdown] is dropped. */
    private fun submit(task: () -> Unit) {
        try {
            workers.execute(task)
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            // Shut down.
        }
    }

    private fun send(data: ByteArray) {
        val multicast = socket ?: return
        val packet = DatagramPacket(data, data.size, group, LocalSend.PORT)
        val interfaces = multicastInterfaces()
        if (interfaces.isEmpty()) {
            runCatching { multicast.send(packet) }
        }
        for (iface in interfaces) {
            runCatching {
                synchronized(multicast) {
                    multicast.networkInterface = iface
                    multicast.send(packet)
                }
            }
        }
    }

    private fun multicastInterfaces(): List<NetworkInterface> =
        Network.localAddresses().mapNotNull { runCatching { NetworkInterface.getByName(it.interfaceName) }.getOrNull() }
            .distinctBy { it.name }
            .filter { runCatching { it.supportsMulticast() }.getOrDefault(false) }

    companion object {
        private const val SCAN_THREADS = 48
    }
}
