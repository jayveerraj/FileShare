package com.jayveerraj.fileshare

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Keeps the receiver and discovery running while the app is open, and keeps a transfer going
 * when the screen is turned off or another app is opened. Stops itself when neither is the case.
 */
class TransferService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var multicastLock: WifiManager.MulticastLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        FileShare.init(this)
        createChannel()
        goForeground(notification(null, null, null))
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        multicastLock = wifi.createMulticastLock("FileShare:discovery").apply {
            setReferenceCounted(false)
            acquire()
        }
        FileShare.start()

        scope.launch {
            combine(FileShare.uiVisible, FileShare.transfer, FileShare.web, FileShare.hotspot) { visible, transfer, web, hotspot ->
                visible || transfer?.isActive == true || web != null || hotspot != null
            }
                .collectLatest { needed ->
                    if (!needed) {
                        // Grace period, so rotating the screen or a quick app switch doesn't stop the receiver.
                        delay(STOP_DELAY_MS)
                        stopSelf()
                    }
                }
        }
        scope.launch {
            combine(FileShare.transfer, FileShare.web, FileShare.hotspot) { transfer, web, hotspot -> Triple(transfer, web, hotspot) }
                .collect { (transfer, web, hotspot) ->
                    // Browsers may download while the screen is off, so the browser link keeps the locks too.
                    holdLocks(transfer?.isActive == true || web != null)
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(transfer, web, hotspot))
                    delay(1000) // At most one notification update per second.
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> FileShare.cancelTransfer()
            ACTION_STOP_SHARING -> {
                FileShare.stopBrowserLink()
                FileShare.stopHotspot()
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) {
        // Android 15 limits data sync services to 6 hours a day.
        FileShare.cancelTransfer()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        FileShare.cancelTransfer()
        FileShare.stop()
        holdLocks(false)
        multicastLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun holdLocks(hold: Boolean) {
        if (hold) {
            if (wifiLock == null) {
                val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "FileShare:transfer").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
            if (wakeLock == null) {
                val power = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FileShare:transfer").apply {
                    setReferenceCounted(false)
                    acquire(6 * 60 * 60 * 1000L)
                }
            }
        } else {
            wifiLock?.let { if (it.isHeld) it.release() }
            wifiLock = null
            wakeLock?.let { if (it.isHeld) it.release() }
            wakeLock = null
        }
    }

    private fun goForeground(notification: Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    private fun notification(transfer: Transfer?, web: WebStatus?, hotspot: HotspotStatus?): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_share)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        if ((transfer == null || !transfer.isActive) && (web != null || hotspot != null)) {
            val stop = PendingIntent.getService(
                this, 2,
                Intent(this, TransferService::class.java).setAction(ACTION_STOP_SHARING),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val text = listOfNotNull(
                hotspot?.let { getString(R.string.notification_hotspot, it.ssid) },
                web?.let { getString(R.string.notification_browser) },
            ).joinToString(" · ")
            return builder.setContentTitle(getString(R.string.notification_sharing))
                .setContentText(text)
                .addAction(0, getString(R.string.stop_sharing), stop)
                .build()
        }
        if (transfer == null || !transfer.isActive) {
            return builder.setContentTitle(getString(R.string.notification_ready))
                .setContentText(getString(R.string.notification_ready_text))
                .build()
        }
        val title = getString(if (transfer.sending) R.string.sending_to else R.string.receiving_from, transfer.peer)
        val cancel = PendingIntent.getService(
            this, 1,
            Intent(this, TransferService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        builder.setContentTitle(title)
            .addAction(0, getString(R.string.cancel), cancel)
        if (transfer.phase == Transfer.Phase.WAITING) {
            builder.setContentText(getString(R.string.waiting_for_accept)).setProgress(0, 0, true)
        } else {
            val percent = if (transfer.bytesTotal > 0) (transfer.bytesDone * 100 / transfer.bytesTotal).toInt() else 0
            builder.setContentText("${Format.size(transfer.bytesDone)} / ${Format.size(transfer.bytesTotal)} · ${Format.speed(transfer.bytesPerSecond)}")
                .setProgress(100, percent, false)
        }
        return builder.build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(CHANNEL_ID, getString(R.string.channel_transfers), NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    companion object {
        private const val CHANNEL_ID = "transfers"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_CANCEL = "com.jayveerraj.fileshare.CANCEL"
        private const val ACTION_STOP_SHARING = "com.jayveerraj.fileshare.STOP_SHARING"
        private const val STOP_DELAY_MS = 5000L

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, TransferService::class.java)) }
        }
    }
}
