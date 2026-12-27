package io.pocketfbt

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build

/** Permission and a user start are checked by PocketSession before the source can open. */
class VoiceTranslationService : Service() {
    private var recordingTicket = 0L
    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(CHANNEL, "离线语音翻译", NotificationManager.IMPORTANCE_LOW)
        channel.setShowBadge(false)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val ticket = intent?.getLongExtra(TICKET, 0L) ?: 0L
        val session = PocketSession.current
        if (intent?.action == STOP) {
            if (session?.voiceTicket == ticket && ticket != 0L) session.stopVoice(stopService = false)
            if (recordingTicket == 0L || recordingTicket == ticket) finish(startId)
            return START_NOT_STICKY
        }
        if (ticket == 0L || session?.voiceTicket != ticket) {
            if (recordingTicket == 0L) finish(startId)
            return START_NOT_STICKY
        }
        try {
            val notification = notification(ticket)
            if (Build.VERSION.SDK_INT >= 30) startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(ID, notification)
            recordingTicket = ticket
            session.voiceForeground(ticket)
        } catch (_: RuntimeException) {
            if (session.voiceTicket == ticket) session.stopVoice("无法启动麦克风后台服务，请在手机前台检查权限后重试。", stopService = false)
            finish(startId)
        }
        return START_NOT_STICKY
    }

    private fun finish(startId: Int) {
        if (stopSelfResult(startId)) {
            recordingTicket = 0L
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
    }

    private fun notification(ticket: Long): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, ID, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), flags)
        val stop = PendingIntent.getService(this, ticket.toInt(), Intent(this, VoiceTranslationService::class.java)
            .setAction(STOP).putExtra(TICKET, ticket), flags)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_status)
            .setContentTitle("PocketOSC · VRChat 头顶字幕")
            .setContentText("游戏开麦时用手机收音，译文自动发往 VRChat。")
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setCategory(Notification.CATEGORY_SERVICE)
            .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .addAction(Notification.Action.Builder(null, "停止语音翻译", stop).build()).build()
    }

    override fun onDestroy() {
        val ticket = recordingTicket
        recordingTicket = 0L
        val session = PocketSession.current
        if (ticket != 0L && session?.voiceTicket == ticket) session.stopVoice(stopService = false)
        super.onDestroy()
    }

    internal companion object {
        const val TICKET = "voice_ticket"
        private const val STOP = "io.pocketfbt.VOICE_STOP"
        private const val CHANNEL = "voice_translation"
        private const val ID = 43
    }
}
