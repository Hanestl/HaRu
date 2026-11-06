package com.hanestl.flule34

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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat

/**
 * 后台播放期间的常驻前台服务。
 *
 * better_player 1.33 只通过 media3 的 PlayerNotificationManager 发媒体通知，不再自带前台服务；
 * 缺少前台服务时 Doze 会掐断 HLS / 长连接，进程也更容易被系统回收。
 * 这里补回旧 vendored 包 BetterPlayerForegroundService 的等价保障：前台通知 + WiFi / 唤醒锁。
 */
class PlaybackForegroundService : Service() {
    companion object {
        private const val TAG = "PlaybackService"
        private const val NOTIFICATION_ID = 20772078
        private const val EXTRA_TITLE = "title"
        private const val WIFI_LOCK_TAG = "flule34:playback:wifi"
        private const val WAKE_LOCK_TAG = "flule34:playback:wake"
        private const val FALLBACK_TITLE = "HaRu"

        /** 单次锁的租约；到期由续租任务重新获取，避免异常情况下永久唤醒。 */
        private const val LOCK_TIMEOUT_MS = 20 * 60 * 1000L
        private const val LOCK_RENEW_INTERVAL_MS = 10 * 60 * 1000L

        fun start(context: Context, title: String?) {
            val intent = Intent(context, PlaybackForegroundService::class.java)
                .putExtra(EXTRA_TITLE, title)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (error: Exception) {
                // Android 12+ 从后台启动前台服务会被系统拒绝；播放继续，只是失去常驻保障。
                Log.w(TAG, "Failed to start playback foreground service", error)
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, PlaybackForegroundService::class.java))
            } catch (error: Exception) {
                Log.w(TAG, "Failed to stop playback foreground service", error)
            }
        }
    }

    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val renewHandler = Handler(Looper.getMainLooper())
    private val renewRunnable = object : Runnable {
        override fun run() {
            releaseLocks()
            acquireLocks()
            renewHandler.postDelayed(this, LOCK_RENEW_INTERVAL_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val title = intent?.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: FALLBACK_TITLE
        createNotificationChannel()
        val notification = buildNotification(title)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        acquireLocks()
        renewHandler.removeCallbacks(renewRunnable)
        renewHandler.postDelayed(renewRunnable, LOCK_RENEW_INTERVAL_MS)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        renewHandler.removeCallbacks(renewRunnable)
        releaseLocks()
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return
        }
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(MainActivity.PLAYER_SERVICE_NOTIFICATION_CHANNEL) != null) {
            return
        }
        val channel = NotificationChannel(
            MainActivity.PLAYER_SERVICE_NOTIFICATION_CHANNEL,
            "媒体播放服务",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "用于保持后台播放稳定运行"
            setSound(null, null)
            enableLights(false)
            enableVibration(false)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(title: String): Notification {
        val contentIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            contentIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, MainActivity.PLAYER_SERVICE_NOTIFICATION_CHANNEL)
            .setContentTitle(title)
            .setContentText("正在后台播放")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(pendingIntent)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    private fun acquireLocks() {
        if (wifiLock?.isHeld != true) {
            try {
                val wifiManager =
                    applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                wifiLock = wifiManager
                    ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, WIFI_LOCK_TAG)
                    ?.apply {
                        setReferenceCounted(false)
                        // WifiLock 没有带超时的 acquire()，由续租任务与 onDestroy 负责释放。
                        acquire()
                    }
            } catch (error: Exception) {
                Log.w(TAG, "Failed to acquire WiFi lock", error)
            }
        }
        if (wakeLock?.isHeld != true) {
            try {
                val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = powerManager
                    ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
                    ?.apply {
                        setReferenceCounted(false)
                        acquire(LOCK_TIMEOUT_MS)
                    }
            } catch (error: Exception) {
                Log.w(TAG, "Failed to acquire wake lock", error)
            }
        }
    }

    private fun releaseLocks() {
        try {
            wifiLock?.takeIf { it.isHeld }?.release()
        } catch (error: Exception) {
            Log.w(TAG, "Failed to release WiFi lock", error)
        }
        wifiLock = null
        try {
            wakeLock?.takeIf { it.isHeld }?.release()
        } catch (error: Exception) {
            Log.w(TAG, "Failed to release wake lock", error)
        }
        wakeLock = null
    }
}