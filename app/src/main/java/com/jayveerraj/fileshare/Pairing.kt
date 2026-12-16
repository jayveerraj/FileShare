package com.jayveerraj.fileshare

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * What the pairing QR code holds: where this device listens and its certificate fingerprint, so
 * the scanning device connects directly, even when discovery doesn't work on the network.
 */
data class PairingCode(val ips: List<String>, val port: Int, val fingerprint: String) {

    fun encode(): String =
        "$SCHEME://pair?ip=${ips.joinToString(",")}&port=$port&fp=${URLEncoder.encode(fingerprint, "UTF-8")}"

    companion object {
        const val SCHEME = "fileshare"
        private val ipv4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")
        private val fingerprintPattern = Regex("^[0-9A-Fa-f]{64}$")

        fun parse(text: String): PairingCode? {
            val uri = runCatching { URI(text.trim()) }.getOrNull() ?: return null
            if (uri.scheme != SCHEME || uri.host != "pair") return null
            val query = uri.rawQuery?.split('&')?.associate {
                val eq = it.indexOf('=')
                if (eq < 0) it to "" else it.substring(0, eq) to URLDecoder.decode(it.substring(eq + 1), "UTF-8")
            } ?: return null
            val ips = query["ip"]?.split(',')?.filter { ipv4.matches(it) && it.split('.').all { part -> part.toInt() <= 255 } }
            val port = query["port"]?.toIntOrNull()?.takeIf { it in 1..65535 }
            val fingerprint = query["fp"]?.takeIf { fingerprintPattern.matches(it) }
            if (ips.isNullOrEmpty() || port == null || fingerprint == null) return null
            return PairingCode(ips, port, fingerprint.uppercase())
        }
    }
}

/** The standard Wi-Fi QR code, which the iPhone and Android cameras offer to join. */
object WifiQr {
    fun encode(ssid: String, password: String?): String {
        val security = if (password.isNullOrEmpty()) "nopass" else "WPA"
        val pass = if (password.isNullOrEmpty()) "" else "P:${escape(password)};"
        return "WIFI:T:$security;S:${escape(ssid)};$pass;"
    }

    private fun escape(value: String) = buildString {
        for (c in value) {
            if (c in "\\;,:\"") append('\\')
            append(c)
        }
    }
}
