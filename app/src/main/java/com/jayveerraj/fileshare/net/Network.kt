package com.jayveerraj.fileshare.net

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/** An IPv4 address of this device on a local network. */
data class LocalAddress(val address: Inet4Address, val prefixLength: Int, val interfaceName: String) {
    val ip: String get() = address.hostAddress ?: ""
}

object Network {
    // VPN, mobile data and virtual interfaces can't reach devices on the same Wi-Fi.
    private val skipped = listOf("tun", "ppp", "rmnet", "ccmni", "dummy", "lo", "v4-", "clat", "ipsec", "veth", "docker")

    /** Local network addresses, Wi-Fi first. */
    fun localAddresses(): List<LocalAddress> {
        val result = ArrayList<LocalAddress>()
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }.getOrNull().orEmpty()
        for (iface in interfaces) {
            val up = runCatching { iface.isUp && !iface.isLoopback }.getOrDefault(false)
            if (!up || skipped.any { iface.name.startsWith(it) }) continue
            for (address in iface.interfaceAddresses) {
                val ip = address.address as? Inet4Address ?: continue
                if (ip.isLoopbackAddress || ip.isLinkLocalAddress) continue
                result.add(LocalAddress(ip, address.networkPrefixLength.toInt(), iface.name))
            }
        }
        return result.sortedBy { if (it.interfaceName.startsWith("wlan")) 0 else 1 }
    }

    /** The other addresses of the /24 around [address] (or the smaller subnet, if it is smaller). */
    fun subnetHosts(address: LocalAddress): List<String> {
        val bytes = address.address.address
        val own = bytes[3].toInt() and 0xFF
        val prefix = address.prefixLength.coerceIn(24, 30)
        val size = 1 shl (32 - prefix)
        val start = own and (size - 1).inv()
        return (start + 1 until start + size - 1)
            .filter { it != own }
            .map { InetAddress.getByAddress(byteArrayOf(bytes[0], bytes[1], bytes[2], it.toByte())).hostAddress!! }
    }
}
