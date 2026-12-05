package app.asel.watchmic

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

/**
 * İki telefon birbirine Hotspot / yerel Wi-Fi üzerinden bağlıyken sistemin bağlantıyı
 * uyutmasını veya koparmasını önleyen kalıcı önplan (Foreground) servisi + Durdur butonu.
 */
class LanSyncService : Service() {

    companion object {
        const val CHANNEL_ID = "watchmic_lan_sync"
        const val NOTIF_ID = 4402
        const val ACTION_START_OR_UPDATE = "app.asel.watchmic.LAN_START_OR_UPDATE"
        const val ACTION_STOP = "app.asel.watchmic.LAN_STOP"
        const val ACTION_SYNC_NOW = "app.asel.watchmic.LAN_SYNC_NOW"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TEXT = "text"
        const val EXTRA_CAN_SYNC = "can_sync"

        fun startOrUpdate(context: Context, title: String, text: String, canSync: Boolean) {
            val intent = Intent(context, LanSyncService::class.java).apply {
                action = ACTION_START_OR_UPDATE
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_TEXT, text)
                putExtra(EXTRA_CAN_SYNC, canSync)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                Bridge.log("LanSyncService başlatılamadı: ${e.message}")
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, LanSyncService::class.java))
            }
        }
    }

    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        acquireLocks()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                LanSyncManager.stopByUser()
                releaseLocks()
                stopAndRemoveNotification()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SYNC_NOW -> {
                LanSyncManager.triggerManualResyncAsync()
                return START_NOT_STICKY
            }
        }

        val title = intent?.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: "Manav Ağ Bağlantısı"
        val text = intent?.getStringExtra(EXTRA_TEXT)?.takeIf { it.isNotBlank() } ?: "Cihazlar arası bağlantı korunuyor"
        val canSync = intent?.getBooleanExtra(EXTRA_CAN_SYNC, false) ?: false

        ensureChannel()
        acquireLocks()
        val notif = buildNotification(title, text, canSync)

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (e: Exception) {
            Bridge.log("LanSyncService foreground hatası: ${e.message}")
        }

        getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, notif)
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        LanSyncManager.stopByUser()
        releaseLocks()
        stopAndRemoveNotification()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        releaseLocks()
        stopAndRemoveNotification()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun acquireLocks() {
        runCatching {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(mode, "watchmic:lan_sync_wifi")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            } else if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        }
        runCatching {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "watchmic:lan_sync_cpu")?.apply {
                    setReferenceCounted(false)
                    acquire(4 * 60 * 60 * 1000L) // En fazla 4 saat güvenli kilit
                }
            } else if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(4 * 60 * 60 * 1000L)
            }
        }
    }

    private fun releaseLocks() {
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wifiLock = null
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    private fun stopAndRemoveNotification() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching { getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID) }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Cihazlar Arası Ağ ve Eşitleme",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Hotspot ve yerel Wi-Fi üzerinden telefon bağlantısını korur"
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(title: String, text: String, canSync: Boolean): Notification {
        val openIntent = Intent(this, ManavActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, LanSyncService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPi)

        if (canSync) {
            val syncIntent = Intent(this, LanSyncService::class.java).apply {
                action = ACTION_SYNC_NOW
            }
            val syncPi = PendingIntent.getService(
                this,
                2,
                syncIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_popup_sync),
                    "Şimdi Eşitle",
                    syncPi
                ).build()
            )
        }

        builder.addAction(
            Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                "Durdur",
                stopPi
            ).build()
        )

        return builder.build()
    }
}
