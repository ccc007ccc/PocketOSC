package io.pocketfbt

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager

/** Lifetime follows user-initiated transfers. Separate from the connected-device session. */
class DownloadService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var library: ComponentLibrary
    private val power by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PocketOSC:downloads")
            .apply { setReferenceCounted(false) }
    }
    private val refresh = object : Runnable {
        override fun run() {
            val progress = library.downloadProgress()
            if (progress == null) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }
            val notification = notification(progress)
            try {
                if (Build.VERSION.SDK_INT >= 29) startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                else startForeground(ID, notification)
                if (!power.isHeld) power.acquire(10 * 60_000L)
            } catch (_: RuntimeException) {
                library.backgroundLimited = true
                stopSelf()
                return
            }
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        library = ComponentLibrary.get(application)
        val channel = NotificationChannel(CHANNEL, "组件下载", NotificationManager.IMPORTANCE_LOW)
        channel.setShowBadge(false)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == PAUSE) library.pauseAll()
        handler.removeCallbacks(refresh)
        refresh.run()
        return START_NOT_STICKY
    }

    private fun notification(progress: DownloadProgress): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), flags)
        val pause = PendingIntent.getService(this, 1, Intent(this, DownloadService::class.java).setAction(PAUSE), flags)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_status)
            .setContentTitle("PocketOSC · 下载组件 ${progress.percent}%").setContentText(progress.titles)
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setProgress(100, progress.percent, false).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .apply {
                if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            }
            .addAction(Notification.Action.Builder(null, "全部暂停", pause).build()).build()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        library.pauseAll()
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(refresh)
        if (power.isHeld) power.release()
        super.onDestroy()
    }

    private companion object {
        const val CHANNEL = "downloads"
        const val ID = 42
        const val PAUSE = "io.pocketfbt.PAUSE_DOWNLOADS"
    }
}

internal data class DownloadProgress(val titles: String, val percent: Int)
