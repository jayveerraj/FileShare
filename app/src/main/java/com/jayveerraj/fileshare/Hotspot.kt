package com.jayveerraj.fileshare

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi

data class HotspotStatus(val ssid: String, val password: String?)

/**
 * This phone's own Wi-Fi network, for when there is no shared Wi-Fi. Android's "local-only
 * hotspot": no internet, just a network the other devices can join.
 */
@RequiresApi(Build.VERSION_CODES.O)
class Hotspot(
    private val context: Context,
    private val onChange: (HotspotStatus?) -> Unit,
    private val onError: (Int) -> Unit,
) {
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null

    /** The caller has checked the location (Android 12 and older) or nearby devices permission. */
    @Suppress("MissingPermission")
    fun start() {
        if (reservation != null) return
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val callback = object : WifiManager.LocalOnlyHotspotCallback() {
            override fun onStarted(started: WifiManager.LocalOnlyHotspotReservation) {
                reservation = started
                onChange(credentials(started))
            }

            override fun onStopped() {
                reservation = null
                onChange(null)
            }

            override fun onFailed(reason: Int) {
                reservation = null
                onChange(null)
                onError(reason)
            }
        }
        try {
            wifi.startLocalOnlyHotspot(callback, Handler(Looper.getMainLooper()))
        } catch (e: Exception) {
            // Missing permission, or Wi-Fi is off and can't be used.
            onError(ERROR_PERMISSION)
        }
    }

    fun stop() {
        reservation?.close()
        reservation = null
        onChange(null)
    }

    @Suppress("DEPRECATION")
    private fun credentials(started: WifiManager.LocalOnlyHotspotReservation): HotspotStatus {
        val (ssid, password) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val config = started.softApConfiguration
            val name = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) config.wifiSsid?.toString() else config.ssid
            name to config.passphrase
        } else {
            started.wifiConfiguration?.SSID to started.wifiConfiguration?.preSharedKey
        }
        return HotspotStatus(ssid?.removeSurrounding("\"") ?: "", password?.removeSurrounding("\""))
    }

    companion object {
        const val ERROR_PERMISSION = -1
    }
}
