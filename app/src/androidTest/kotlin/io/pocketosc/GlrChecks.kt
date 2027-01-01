package io.pocketosc

import android.content.Context
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Bundle
import io.pocketosc.core.FaceFrame
import io.pocketosc.osc.FaceOutput
import io.pocketosc.pose.FACE_MODEL
import io.pocketosc.pose.GLR_MODEL
import io.pocketosc.pose.FaceDevices
import io.pocketosc.pose.HolisticEngine
import io.pocketosc.solve.PoseSolver
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference

/** Opt-in replay on an app-private display. No camera, personal media or external OSC peer. */
internal object GlrChecks {
    private val clips = listOf(
        "d956a3e23cd7ead4bb032182ff119a0dbf415ed803c93e6246f96b3c85bcc9e3" to 31..49,
        "69db0a093568a01890af4e23d10c3853a9cd1d22f852ec1437dd6a094f2a48b7" to 50..62,
        "de9e5a2e562ea67d542d807e345967a6355f0b3bb501c1a22353d946722c59c5" to 51..69,
        "048f054b804fb68205739d21621ea324876a7bc59ee4731bbce05717edaf3940" to 45..60,
    )

    fun run(app: Context, report: Bundle, devices: FaceDevices) {
        val times = mutableListOf<Long>()
        val frames = mutableListOf<FaceFrame>()
        val start = System.nanoTime()
        val backend = mutableSetOf<String>()
        HolisticEngine.open(app, enhanced = true, devices = devices).use { engine ->
            report.putLong("open_ms", (System.nanoTime() - start) / 1_000_000)
            for (id in listOfNotNull(FACE_MODEL, GLR_MODEL, devices.runtime(true))) {
                check(!AppComponents.get(app).reserveRemoval(id))
            }
            clips.forEachIndexed { i, (digest, extended) ->
                val bytes = File(app.filesDir, "glr${i+1}.mp4").readBytes()
                check(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
                    "%02x".format(it)
                } == digest)
                val reader = MediaMetadataRetriever()
                val samples = mutableListOf<FaceFrame>()
                try {
                    // Decode exactly the small, verified clip without reopening it through MediaProvider.
                    reader.setDataSource(object : MediaDataSource() {
                        override fun getSize() = bytes.size.toLong()
                        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                            if (position < 0 || position >= bytes.size) return -1
                            val start = position.toInt()
                            val count = minOf(size, bytes.size - start)
                            bytes.copyInto(buffer, offset, start, start + count)
                            return count
                        }
                        override fun close() = Unit
                    })
                    check(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT) == "100")
                    for (k in 0 until 100 step 5) {
                        val batch = reader.getFramesAtIndex(k, 5)
                        check(batch.size == 5)
                        for (bitmap in batch) try {
                            val then = System.nanoTime()
                            val value = engine.estimate(bitmap, (i * 120 + samples.size + 1) * 100_000_000L,
                                610.0, PoseSolver.Smoothing.BALANCED)
                            if (samples.size > 1) times += (System.nanoTime() - then) / 1000
                            if (samples.size >= 10) backend.add(value.backend)
                            check(value.controls.values().values.all { it.isFinite() })
                            samples.add(value.controls)
                        } finally {
                            if (!bitmap.isRecycled) bitmap.recycle()
                        }
                    }
                } finally { reader.release() }
                val level = samples.map { it.value("v2/TongueOut") }
                val detected = samples.count { it.detected(FaceFrame.FACE) }
                val hit = extended.count { level[it] >= .25f }
                val falseHits = level.indices.filter { it !in extended && level[it] >= .25f }
                val peak = (100 * level.max()).toInt()
                report.putString("clip$i", "faces=$detected peak=$peak hit=$hit/${extended.count()} other=$falseHits")
                check(detected >= 90 && peak >= 50 && hit * 2 >= extended.count() && falseHits.isEmpty()) {
                    report.getString("clip$i").orEmpty()
                }
                frames.addAll(samples)
            }
        }
        report.putString("backend", backend.joinToString())
        times.sort()
        report.putString("analysis_us", "n=${times.size} p50=${times[times.size/2]} p95=${times[times.size*95/100]}")
        check(backend.single() == "Holistic · ${devices.holistic}  ·  GLR · ${devices.glr}")
        verifyPackets(frames.maxBy { it.value("v2/TongueOut") })
        report.putString("tongueOsc", "native+v2+reset")
    }

    private fun verifyPackets(frame: FaceFrame) {
        check(frame.value("v2/TongueOut") > .5f)
        val failure = AtomicReference<String>()
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { socket ->
            socket.soTimeout = 3000
            val output = FaceOutput("127.0.0.1", socket.localPort,
                FaceOutput.Options(true, true, false, false), failure::set)
            output.use {
                output.submit(frame, 0)
                for (reset in listOf(false, true)) {
                    if (reset) output.close()
                    val pending = mutableSetOf("/tracking/face/v1", "/avatar/parameters/v2/TongueOut",
                        "/avatar/parameters/v2/TongueX", "/avatar/parameters/v2/TongueY")
                    while (pending.isNotEmpty()) {
                        val packet = DatagramPacket(ByteArray(192), 192)
                        socket.receive(packet)
                        val addr = String(packet.data, 0, packet.data.indexOf(0), Charsets.US_ASCII)
                        if (!pending.remove(addr)) continue
                        val data = ByteBuffer.wrap(packet.data)
                        fun expected(name: String) = if (reset) 0f else frame.value(name)
                        if (addr == "/tracking/face/v1") {
                            check(packet.length == 132 && data.getInt(24) == 102)
                            val x = expected("v2/TongueX")
                            val y = expected("v2/TongueY")
                            listOf(expected("v2/TongueOut"), y, -y, x, -x).forEachIndexed { n, value ->
                                check((data.get(28 + 86 + n).toInt() and 255) ==
                                    Math.round(value.coerceIn(0f, 1f) * 255))
                            }
                            check((91..103).all { data.get(28 + it).toInt() == 0 })
                        } else check(data.getFloat(packet.length - 4) ==
                            expected(addr.removePrefix("/avatar/parameters/")))
                    }
                }
            }
            check(failure.get() == null)
        }
    }
}
