package io.pocketosc.service

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import io.pocketosc.MainActivity
import io.pocketosc.R
import io.pocketosc.PocketSession
import io.pocketosc.components.ComponentLibrary

/** Lifetime follows user-initiated transfers. Separate from the connected-device session. */
class DownloadService : LocalizedService(CHANNEL, R.string.download_channel, ID) {
    private fun progress() = library.downloadProgress() ?: PocketSession.current?.extensionPackages?.progress
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var library: ComponentLibrary
    private val power by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PocketOSC:downloads")
            .apply { setReferenceCounted(false) }
    }
    private val refresh = object : Runnable {
        override fun run() {
            val progress = progress()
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
    }

    override fun currentNotification() = progress()?.let(::notification)

    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            PAUSE -> library.pauseAll()
            CANCEL_EXTENSION -> PocketSession.current?.extensionPackages?.discard()
        }
        handler.removeCallbacks(refresh)
        // A short transfer or a quick cancellation can finish before Android
        // delivers the start. Fulfil the foreground-service contract even then.
        if (intent?.action == null && progress() == null) {
            val idle = Notification.Builder(messages, CHANNEL).setSmallIcon(R.drawable.ic_status)
                .setContentTitle(messages.getString(R.string.download_channel))
                .setOnlyAlertOnce(true).build()
            try {
                if (Build.VERSION.SDK_INT >= 29) startForeground(ID, idle, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                else startForeground(ID, idle)
            } catch (_: RuntimeException) {
                library.backgroundLimited = true
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        refresh.run()
        return START_NOT_STICKY
    }

    private fun notification(progress: DownloadProgress): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), flags)
        val extension = progress.extension
        val button = if (extension) R.string.action_cancel else R.string.download_pause
        val action = if (extension) CANCEL_EXTENSION else PAUSE
        val pause = PendingIntent.getService(this, 1, Intent(this, DownloadService::class.java).setAction(action), flags)
        return Notification.Builder(messages, CHANNEL).setSmallIcon(R.drawable.ic_status)
            .setContentTitle(messages.getString(R.string.download_title, progress.percent)).setContentText(progress.titles)
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setProgress(100, progress.percent, false).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .apply {
                if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            }
            .addAction(Notification.Action.Builder(null, messages.getString(button), pause).build()).build()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        library.pauseAll()
        PocketSession.current?.extensionPackages?.discard()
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
        const val CANCEL_EXTENSION = "io.pocketosc.CANCEL_EXTENSION_DOWNLOAD"
        const val PAUSE = "io.pocketosc.PAUSE_DOWNLOADS"
    }
}

internal data class DownloadProgress(val titles: String, val percent: Int, val extension: Boolean = false)
