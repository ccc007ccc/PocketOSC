package io.pocketosc

import android.Manifest
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import io.pocketosc.chat.textProblem
import io.pocketosc.network.LOCAL_OSC_HOST
import io.pocketosc.network.OscTarget
import io.pocketosc.translation.AudioSource
import io.pocketosc.translation.Segmenter
import io.pocketosc.translation.TranslationOptions
import io.pocketosc.translation.VoiceStreamPhase
import io.pocketosc.translation.loadOfflineBenchmarkAudio
import io.pocketosc.translation.voiceCaptureLock
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking

/** Real foreground service, models and UDP output. Only the bundled synthetic PCM can enter capture. */
internal object VoiceDeviceCheck {
    private class FixtureSource(private val pcm: ShortArray) : AudioSource {
        val opens = AtomicInteger()
        val closes = AtomicInteger()
        val frames = AtomicInteger()
        val position = AtomicInteger(pcm.size)

        override fun open() { check(opens.incrementAndGet() == 1) }
        override fun close() { closes.incrementAndGet() }

        fun play() {
            check(opens.get() == 1 && closes.get() == 0)
            check(position.compareAndSet(pcm.size, 0))
        }

        override fun read(): ShortArray {
            SystemClock.sleep(Segmenter.FRAME_MS.toLong())
            val frame = ShortArray(Segmenter.FRAME_SAMPLES)
            val start = position.get()
            if (start < pcm.size) {
                val end = minOf(start + frame.size, pcm.size)
                pcm.copyInto(frame, startIndex = start, endIndex = end)
                position.set(end)
            }
            frames.incrementAndGet()
            return frame
        }
    }

    private fun DatagramSocket.caption(timeoutMs: Long): String? {
        soTimeout = timeoutMs.coerceAtLeast(1).toInt()
        val packet = DatagramPacket(ByteArray(1024), 1024)
        try { receive(packet) } catch (_: SocketTimeoutException) { return null }
        val fields = String(packet.data, 0, packet.length, Charsets.UTF_8).split('\u0000').filter(String::isNotEmpty)
        check(packet.address == localAddress && packet.length % 4 == 0 && fields.size == 3 &&
            fields[0] == "/chatbox/input" && fields[1] == ",sTF" && textProblem(fields[2]).isEmpty()) {
            "Expected a silent OSC chatbox post from loopback"
        }
        return fields[2]
    }

    @JvmStatic fun run(test: Instrumentation, settings: String, results: Bundle) {
        val app = test.targetContext
        check(app.packageName == "io.pocketosc.check")
        // Android still requires this grant to promote the microphone foreground service.
        check(app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        val loopback = InetAddress.getByName(LOCAL_OSC_HOST)
        check(loopback.isLoopbackAddress)
        val source = FixtureSource(runBlocking { loadOfflineBenchmarkAudio(app) })
        fun <T> ui(block: () -> T): T = FutureTask(block).also { test.runOnMainSync(it) }.get()
        fun await(timeoutMs: Long = 5_000, reason: () -> String, ready: () -> Boolean) {
            val until = SystemClock.elapsedRealtime() + timeoutMs
            while (!ready()) {
                check(SystemClock.elapsedRealtime() < until, reason)
                SystemClock.sleep(40)
            }
        }
        DatagramSocket(0, loopback).use { socket ->
            val target = OscTarget(LOCAL_OSC_HOST, socket.localPort)
            val prefs = app.getSharedPreferences(settings, Context.MODE_PRIVATE)
            check(prefs.edit().clear().putBoolean("oscAutomatic", false)
                .putString("address", target.host).putString("port", target.port.toString()).commit())
            val activity = test.startActivitySync(Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            val session = activity.tools
            val notice = {
                ui { session.voiceNotice.ifEmpty { session.voice?.status.orEmpty() } }
                    .ifEmpty { "Missing synthetic voice output" }
            }
            try {
                await(90_000, { "Install and verify speech and translation models in .check" }) { ui { session.speechReady } }
                val voice = ui {
                    check(session.screen === activity && session.osc.target == target && session.voice == null)
                    val choices = TranslationOptions(targets = listOf("zh"), showOriginal = false)
                    check(session.setCaptionOptions(choices))
                    session.ui.page = Page.CAPTIONS
                    session.startVoice(target, choices, source = source)
                    checkNotNull(session.voice) { session.voiceNotice }
                }
                await(reason = notice) { ui { session.voice === voice && voice.captureReady } }
                val started = SystemClock.elapsedRealtime()
                results.putString("voiceBackend", ui { session.speechBackend.name })
                val ticket = ui {
                    check(session.targetLocked && !session.setTarget(OscTarget()))
                    session.voiceTicket.also { check(it != 0L) }
                }
                fun playAndCheck(): Long {
                    check(ui { session.voice === voice && voice.captureReady && session.voiceTicket == ticket }, notice)
                    val playedAt = System.nanoTime() / 1_000_000
                    source.play()
                    val text = checkNotNull(socket.caption(18_000), notice)
                    val elapsed = System.nanoTime() / 1_000_000 - playedAt
                    check("蓝" in text && "等" in text && !text.contains("portal", ignoreCase = true)) {
                        "Expected the Chinese translation of the synthetic English phrase"
                    }
                    await(reason = notice) { ui {
                        session.voice === voice && session.lastVoiceCaption == text && voice.captionCapturedAt >= playedAt &&
                            voice.stream.phase == VoiceStreamPhase.FINAL && voice.transcript.contains("blue", ignoreCase = true)
                    } }
                    return elapsed
                }

                // The socket only receives. No OSC game event or OSCQuery reply ever starts or extends capture.
                results.putLong("voiceFirstCaptionMs", playAndCheck())
                val beforeSilence = source.frames.get()
                val quietMs = (started + 13_000 - SystemClock.elapsedRealtime()).coerceAtLeast(500)
                check(socket.caption(quietMs) == null) { "Silence produced a duplicate caption" }
                check(source.frames.get() > beforeSilence) { "Capture stalled during silence" }
                val secondStart = SystemClock.elapsedRealtime() - started
                check(secondStart > 12_000)
                results.putLong("voiceSecondStartMs", secondStart)
                results.putLong("voiceSecondCaptionMs", playAndCheck())

                // Stop in the middle of a third utterance while it still has unprocessed speech.
                source.play()
                await(reason = notice) { source.position.get() in 16_000..32_000 && ui { voice.level > 0f } }
                ui {
                    check(session.voice === voice && session.voiceTicket == ticket && voice.captureReady)
                    session.stopVoice()
                    check(session.voice == null && session.voiceTicket == 0L && !session.targetLocked)
                    check(!voice.captureReady && voice.pages.isEmpty() && voice.stream.text.isEmpty() && voice.transcript.isEmpty())
                }
                await(reason = { "Synthetic source or capture lock was not released" }) {
                    source.closes.get() == 1 && !voiceCaptureLock.isLocked
                }
                val frames = source.frames.get()
                check(socket.caption(5_000) == null) { "A tail caption escaped after stop" }
                check(source.opens.get() == 1 && source.closes.get() == 1 && source.frames.get() == frames)
                check(ui { session.voice == null && session.lastVoiceCaption.isEmpty() })
                results.putInt("voiceReadFrames", frames)
                results.putString("voiceCapture", "PASS")
            } finally {
                ui { session.stopAll(); activity.finish() }
                test.waitForIdleSync()
                prefs.edit().clear().commit()
            }
        }
    }
}
