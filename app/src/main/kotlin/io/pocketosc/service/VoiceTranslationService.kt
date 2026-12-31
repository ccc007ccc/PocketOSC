package io.pocketosc.service

import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import androidx.compose.runtime.snapshotFlow
import io.pocketosc.MainActivity
import io.pocketosc.PocketSession
import io.pocketosc.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Permission and a user start are checked by PocketSession before the source can open. */
class VoiceTranslationService : LocalizedService(CHANNEL, R.string.voice_channel, ID) {
    private var recordingTicket = 0L
    private var picoCapture: Job? = null
    override fun onBind(intent: Intent?) = null

    override fun currentNotification() = recordingTicket.takeIf {
        it != 0L && PocketSession.current?.voiceTicket == it
    }?.let(::notification)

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
            picoCapture?.cancel()
            picoCapture = if (intent?.getBooleanExtra(PICO, false) == true) watchPicoInput(session, ticket) else null
            session.voiceForeground(ticket)
        } catch (_: RuntimeException) {
            if (session.voiceTicket == ticket) session.stopVoice("无法启动麦克风后台服务，请在手机前台检查权限后重试。", stopService = false)
            finish(startId)
        }
        return START_NOT_STICKY
    }

    private fun finish(startId: Int) {
        picoCapture?.cancel()
        picoCapture = null
        if (stopSelfResult(startId)) {
            recordingTicket = 0L
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
    }

    /** Keep the CPU available for capture and inference while the 2D window is in the
     * background. Never keep the display on or ask Android to change audio priorities. */
    private fun watchPicoInput(session: PocketSession, ticket: Long) =
        CoroutineScope(Dispatchers.Main.immediate).launch {
            var waiting = false
            snapshotFlow { session.voice?.inputSilenced }
                .collectLatest { silenced ->
                    if (silenced == null || session.voiceTicket != ticket) return@collectLatest
                    if (waiting != silenced) {
                        waiting = silenced
                        runCatching { refreshNotification() }
                    }
                    if (waiting) return@collectLatest
                    val power = try {
                        getSystemService(PowerManager::class.java)
                            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PocketOSC:captions")
                            .apply { setReferenceCounted(false) }
                    } catch (_: RuntimeException) { return@collectLatest }
                    try {
                        while (session.voiceTicket == ticket) {
                            // Firmware may restrict wake locks. Keep the microphone service usable.
                            try { power.acquire(30 * 60_000L) } catch (_: RuntimeException) { break }
                            delay(20 * 60_000L)
                        }
                    } finally {
                        runCatching { if (power.isHeld) power.release() }
                    }
                }
        }

    private fun notification(ticket: Long): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, ID, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), flags)
        val stop = PendingIntent.getService(this, ticket.toInt(), Intent(this, VoiceTranslationService::class.java)
            .setAction(STOP).putExtra(TICKET, ticket), flags)
        return Notification.Builder(messages, CHANNEL).setSmallIcon(R.drawable.ic_status)
            .setContentTitle(messages.getString(R.string.voice_title))
            .setContentText(messages.getString(when {
                PocketSession.current?.voice?.inputSilenced == true -> R.string.cap_input_wait_hint
                PocketSession.current?.followGameMic == true -> R.string.cap_follow_notice
                else -> R.string.voice_message
            }))
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setCategory(Notification.CATEGORY_SERVICE)
            .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .addAction(Notification.Action.Builder(null, messages.getString(R.string.voice_stop), stop).build()).build()
    }

    override fun onDestroy() {
        picoCapture?.cancel()
        picoCapture = null
        val ticket = recordingTicket
        recordingTicket = 0L
        val session = PocketSession.current
        if (ticket != 0L && session?.voiceTicket == ticket) session.stopVoice(stopService = false)
        super.onDestroy()
    }

    internal companion object {
        const val TICKET = "voice_ticket"
        const val PICO = "pico_capture"
        private const val STOP = "io.pocketosc.VOICE_STOP"
        private const val CHANNEL = "voice_translation"
        private const val ID = 43
    }
}
