package io.pocketosc.service

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import io.pocketosc.MainActivity
import io.pocketosc.PocketSession
import io.pocketosc.R

/** Keeps only explicit connected-device sessions alive. No automatic restart or saved broadcast. */
class SessionService : LocalizedService(CHANNEL, R.string.session_channel, ID) {
    private val handler = Handler(Looper.getMainLooper())
    private val power by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PocketOSC:session")
            .apply { setReferenceCounted(false) }
    }
    private val renew = object : Runnable {
        override fun run() {
            power.acquire(30 * 60_000L)
            handler.postDelayed(this, 20 * 60_000L)
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun currentNotification() = PocketSession.current?.takeIf { it.ongoing }?.let(::notification)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val session = PocketSession.current
        if (intent?.action == STOP) session?.stopAll()
        if (intent?.action == MUTE) session?.chat?.stop()
        if (session == null || !session.ongoing) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        try {
            val status = notification(session)
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, status, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            else startForeground(ID, status)
            if (!power.isHeld) renew.run()
        } catch (_: RuntimeException) {
            session.serviceFailed()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun notification(session: PocketSession): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), flags)
        fun action(id: String, label: String): Notification.Action {
            val pending = PendingIntent.getService(this, 0, Intent(this, SessionService::class.java).setAction(id), flags)
            return Notification.Action.Builder(null, label, pending).build()
        }
        val tasks = listOfNotNull(when {
            session.monitor.retry > 0 -> messages.getString(R.string.session_reconnect, session.monitor.retry)
            session.monitor.running -> messages.getString(R.string.session_quest)
            else -> null
        },
            if (session.heart.running) messages.getString(R.string.heart_title) else null,
            if (session.chat.publishing) messages.getString(R.string.session_repeat, session.chat.input.seconds) else null,
            if (session.remote.enabled()) messages.getString(
                if (session.webMicrophone.active) R.string.web_mic_active else R.string.session_web) else null,
            if (session.extensionSharing.active) messages.getString(R.string.extensions_sharing) else null,
            if (session.sharing.active) messages.getString(if (session.sharing.hosting != null)
                R.string.sharing_host_notification else R.string.sharing_guest_notification) else null)
        return Notification.Builder(messages, CHANNEL).setSmallIcon(R.drawable.ic_status)
            .setContentTitle(messages.getString(R.string.session_title)).setContentText(tasks.joinToString(" · "))
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setCategory(Notification.CATEGORY_SERVICE)
            .apply {
                if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                if (session.chat.publishing) addAction(action(MUTE, messages.getString(R.string.session_mute)))
            }.addAction(action(STOP, messages.getString(R.string.session_stop))).build()
    }

    override fun onDestroy() {
        handler.removeCallbacks(renew)
        if (power.isHeld) power.release()
        super.onDestroy()
    }

    private companion object {
        const val CHANNEL = "sessions"
        const val ID = 41
        const val STOP = "io.pocketosc.STOP"
        const val MUTE = "io.pocketosc.MUTE"
    }
}
