package io.pocketosc.heart

import android.os.SystemClock
import androidx.compose.runtime.*
import java.io.Closeable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Bluetooth SIG Heart Rate Measurement (0x2A37). Discard energy and RR data. */
internal fun heartRate(packet: ByteArray): Int? {
    if (packet.size < 2) return null
    val flags = packet[0].toInt() and 255
    if (flags and 6 == 4) return null // Supported sensor contact, currently off the body.
    val wide = flags and 1 != 0
    val length = (if (wide) 3 else 2) + (if (flags and 8 != 0) 2 else 0)
    val extra = packet.size - length
    if (if (flags and 16 == 0) extra != 0 else extra < 2 || extra % 2 != 0) return null
    val bpm = (packet[1].toInt() and 255) + if (wide) (packet[2].toInt() and 255) * 256 else 0
    return bpm.takeIf { it in 1..300 }
}

internal interface HeartRadio {
    interface Device {
        val label: String
        fun connect(measurement: (Int?) -> Unit, lost: () -> Unit): Closeable
    }

    fun unavailable(): HeartStatus?
    fun scan(found: (Device) -> Unit, failed: () -> Unit): Closeable
}

internal enum class HeartStatus {
    IDLE, UNSUPPORTED, PERMISSION, BLUETOOTH_OFF, LOCATION_OFF, SCANNING, EMPTY, CHOOSE,
    SCAN_FAILED, CONNECTING, WAITING, RECEIVING, LOST
}

/** UI-thread owner. A closed scan or GATT connection can still deliver callbacks. */
internal class HeartMonitor(
    private val radio: HeartRadio,
    private val scope: CoroutineScope,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val changed: () -> Unit
) {
    var status by mutableStateOf(HeartStatus.IDLE)
        private set
    var devices by mutableStateOf(emptyList<HeartRadio.Device>())
        private set
    var selected by mutableStateOf<String?>(null)
        private set
    val running get() = selected != null
    val scanning get() = status == HeartStatus.SCANNING
    private data class Sample(val value: Int, val at: Long)
    private var sample by mutableStateOf<Sample?>(null)
    val bpm get() = sample?.takeIf { now() - it.at in 0 until FRESH_MS }?.value
    private var generation = 0L
    val revision get() = generation
    private var webScan = false
    private var handle: Closeable? = null
    private var timer: Job? = null

    val needsPermission get() = radio.unavailable() == HeartStatus.PERMISSION

    fun scan(web: Boolean = false) {
        if (running || scanning) return
        reset()
        webScan = web
        radio.unavailable()?.let { status = it; return }
        val id = generation
        status = HeartStatus.SCANNING
        try {
            handle = radio.scan({ device ->
                if (generation == id && devices.size < 24) devices = devices + device
            }, { if (generation == id) stop(HeartStatus.SCAN_FAILED) })
            timer = scope.launch {
                delay(12_000)
                if (generation == id) finishScan()
            }
        } catch (_: RuntimeException) {
            stop(radio.unavailable() ?: HeartStatus.SCAN_FAILED)
        }
    }

    fun finishScan() {
        if (!scanning) return
        closeHandle()
        status = if (devices.isEmpty()) HeartStatus.EMPTY else HeartStatus.CHOOSE
    }

    fun leavePage(web: Boolean = false) {
        if (web == webScan && (scanning || devices.isNotEmpty())) stop()
    }

    fun connect(device: HeartRadio.Device) {
        if (running || device !in devices) return
        reset()
        radio.unavailable()?.let { status = it; return }
        val id = generation
        selected = device.label
        status = HeartStatus.CONNECTING
        changed()
        if (id != generation) return // Foreground service failed to start.
        try {
            handle = device.connect({ value ->
                if (id == generation) {
                    val hadSample = sample != null
                    sample = value?.let { Sample(it, now()) }
                    status = if (value == null) HeartStatus.WAITING else HeartStatus.RECEIVING
                    if (hadSample && value == null) changed()
                    watch(id, if (value == null) SILENCE_MS else FRESH_MS)
                }
            }, { if (id == generation) stop(HeartStatus.LOST) })
            watch(id, 20_000)
        } catch (_: RuntimeException) {
            stop(radio.unavailable() ?: HeartStatus.LOST)
        }
    }

    private fun watch(id: Long, interval: Long) {
        timer?.cancel()
        timer = scope.launch {
            delay(interval)
            if (id != generation) return@launch
            if (sample != null) {
                sample = null
                status = HeartStatus.WAITING
                changed()
                delay(SILENCE_MS - FRESH_MS)
            }
            if (id == generation) stop(HeartStatus.LOST)
        }
    }

    fun stop() = stop(HeartStatus.IDLE)

    private fun stop(end: HeartStatus) {
        val notify = running
        reset()
        status = end
        if (notify) changed()
    }

    private fun reset() {
        closeHandle()
        webScan = false
        selected = null
        devices = emptyList()
        sample = null
    }

    private fun closeHandle() {
        generation++
        timer?.cancel()
        timer = null
        handle?.close()
        handle = null
    }

    private companion object {
        const val FRESH_MS = 6_000L
        const val SILENCE_MS = 30_000L
    }
}
