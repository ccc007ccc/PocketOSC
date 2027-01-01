package io.pocketosc

import android.app.Instrumentation
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.SystemClock
import io.pocketosc.components.Phase
import io.pocketosc.core.FaceFrame
import io.pocketosc.osc.FaceOutput
import io.pocketosc.pose.FACE_MODEL
import io.pocketosc.pose.GLR_MODEL
import io.pocketosc.pose.FaceDevice
import io.pocketosc.pose.FaceDevices
import io.pocketosc.pose.HolisticEngine
import io.pocketosc.solve.PoseSolver
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicReference

/** Public fixtures only. No camera or game needed. Run in the isolated test package. */
internal object FaceChecks {
    private val samples = mapOf(
        "portrait" to "a6f11efaa834706db23f275b6115058fa87fc7f14362681e6abe14e82749de3e",
        "male_full_height_hands" to "8a7fe5be8b90d6078b09913ca28f7e5d342f8d3cde856ab4e3327d2970b887f8",
        "pose" to "c8a830ed683c0276d713dd5aeda28f415f10cd6291972084a40d0d8b934ed62b",
    )

    @JvmStatic fun run(test: Instrumentation, activity: MainActivity, results: Bundle, motion: Boolean, glrReplay: String?) {
        val app = test.targetContext
        check(app.packageName == "io.pocketosc.check")
        fun <T> ui(block: () -> T) = FutureTask(block).also { test.runOnMainSync(it) }.get()
        val library = activity.tools.components
        val devices = when (glrReplay) {
            null, "gpu", "hands" -> FaceDevices()
            "cpu" -> FaceDevices(glr = FaceDevice.CPU)
            "npu", "handsNpu" -> FaceDevices(glr = FaceDevice.NPU)
            "holisticCpu", "handsCpu" -> FaceDevices(holistic = FaceDevice.CPU)
            "bothCpu" -> FaceDevices(FaceDevice.CPU, FaceDevice.CPU)
            "cpuNpu" -> FaceDevices(FaceDevice.CPU, FaceDevice.NPU)
            else -> error("Unsupported GLR replay $glrReplay")
        }
        val enhanced = glrReplay != null
        val runtime = devices.runtime(enhanced)
        if (runtime != null) check(activity.models.glrNpu)
        for (id in listOfNotNull(if (enhanced) GLR_MODEL else FACE_MODEL, runtime)) {
            fun state() = ui { library[id] }
            val until = SystemClock.elapsedRealtime() + 240_000
            while (state().phase == Phase.CHECKING && SystemClock.elapsedRealtime() < until) SystemClock.sleep(50)
            if (!state().ready) {
                check(ui { library.download(id) })
                while (!state().ready) {
                    val s = state()
                    check(s.phase != Phase.FAILED && SystemClock.elapsedRealtime() < until) { s.toString() }
                    SystemClock.sleep(100)
                }
            }
        }
        results.putString("holistic", "verified")
        if (glrReplay != null && !glrReplay.startsWith("hands")) {
            GlrChecks.run(app, results, devices)
            return
        }
        if (motion || glrReplay != null) {
            val clip = File(app.filesDir, "asl.webm")
            check(clip.length() == 13_073_618L)
            val sha = MessageDigest.getInstance("SHA-256")
            clip.inputStream().use { stream ->
                val block = ByteArray(16_384)
                while (true) {
                    val size = stream.read(block)
                    if (size < 0) break
                    sha.update(block, 0, size)
                }
            }
            check(sha.digest().joinToString("") { "%02x".format(it) } ==
                "b9a315c2c4f3e22eb072f0d20dca7df1c383ca254bceadd7d7de79f215e196be")
            HolisticEngine.open(app, enhanced, devices).use { motionReplay(clip, it, results) }
            return
        }
        val frames = ArrayList<FaceFrame>()
        for ((name, digest) in samples) {
            val bytes = File(app.filesDir, "$name.jpg").readBytes()
            val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            check(sha == digest)
            HolisticEngine.open(app).use { engine ->
                check(!AppComponents.get(app).reserveRemoval(FACE_MODEL))
                val timings = mutableListOf<Long>()
                var frame = FaceFrame.EMPTY
                var dots = ""
                repeat(12) { n ->
                    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    val start = System.nanoTime()
                    val analysis = engine.estimate(bitmap, (n + 1) * 33_333_333L, 920.0, PoseSolver.Smoothing.STABLE)
                    if (n >= 2) timings.add((System.nanoTime() - start) / 1_000_000)
                    check(analysis.controls.values().values.all { it.isFinite() })
                    if (!bitmap.isRecycled) bitmap.recycle()
                    frame = analysis.controls
                    dots = listOf(analysis.outline, analysis.left, analysis.right).joinToString("/") { (it.size / 2).toString() }
                    frames.add(frame)
                }
                results.putString(name, "mask=${frame.visible()} channels=${frame.values().size} overlay=$dots medianMs=${timings.sorted()[5]}")
            }
        }
        check(frames.any { it.visible() == 15 }) { "No simultaneous face, both hands and shoulders" }
        val address = InetAddress.getByName("127.0.0.1")
        val failure = AtomicReference<String>()
        DatagramSocket(0, address).use { receiver ->
            receiver.soTimeout = 2500
            val frame = frames.maxBy { it.values().size + if (it.detected(FaceFrame.FACE)) 100 else 0 }
            FaceOutput("127.0.0.1", receiver.localPort, FaceOutput.Options(true, true, true, true), failure::set).use { output ->
                output.submit(frame, 0)
                val paths = mutableSetOf<String>()
                // Pitch and yaw share one packet. The three tracking state flags are OSC booleans.
                val expected = frame.values().size - 1 + 3 + 1 // plus the native 102-byte blob
                repeat(expected) {
                    val packet = DatagramPacket(ByteArray(192), 192)
                    receiver.receive(packet)
                    val path = String(packet.data, 0, packet.data.indexOf(0), Charsets.US_ASCII)
                    val data = ByteBuffer.wrap(packet.data, 0, packet.length)
                    if (path == "/avatar/parameters/v2/JawOpen")
                        check(data.getFloat(packet.length - 4) == frame.value("v2/JawOpen"))
                    if (path == "/tracking/face/v1") {
                        check(packet.length == 132 && data.getInt(24) == 102)
                        check(data.get(20).toInt() == 44 && data.get(21).toInt() == 98)
                        check((data.get(28 + 36).toInt() and 255) == Math.round(frame.value("v2/JawOpen") * 255))
                        check((data.get(28 + 9).toInt() and 255) == Math.round(frame.value("v2/EyeClosedLeft") * 255))
                        check((86..103).all { data.get(28 + it).toInt() == 0 })
                    }
                    paths.add(path)
                }
                check("/tracking/eye/CenterPitchYaw" in paths && "/tracking/eye/EyesClosedAmount" in paths)
                check("/avatar/parameters/v2/JawOpen" in paths && failure.get() == null)
                check("/avatar/parameters/PocketOSC/Hand/Left/Grip" in paths)
                check("/avatar/parameters/PocketOSC/Hand/Right/Grip" in paths)
                check("/avatar/parameters/PocketOSC/Upper/Turn" in paths)
                check("/avatar/parameters/ExpressionTrackingActive" in paths)
                check("/avatar/parameters/EyeTrackingActive" in paths)
                check("/avatar/parameters/LipTrackingActive" in paths)
                check("/tracking/face/v1" in paths && paths.size == expected)
                results.putString("nativeFace", "102 bytes, jaw, left blink and padding verified")
                results.putInt("udpPaths", paths.size)
            }
        }
    }

    /** Read only the picture. Sample a continuous shot every other frame at 30000/1001 Hz. */
    private fun motionReplay(clip: File, engine: HolisticEngine, results: Bundle) {
        val frames = mutableListOf<FaceFrame>()
        val times = mutableListOf<Long>()
        val pictures = FaceClip.decode(clip) { image, timestamp ->
            val then = System.nanoTime()
            val analysis = engine.estimate(image, timestamp, 920.0, PoseSolver.Smoothing.STABLE)
            val frame = analysis.controls
            times += (System.nanoTime() - then) / 1000
            check(frame.values().values.all { it.isFinite() })
            frames.add(frame)
        }
        times.sort()
        results.putString("analysis_us", "p50=${times[times.size/2]} p95=${times[times.size*95/100]}")
        if (frames.any { "v2/TongueOut" in it.values() }) {
            val out = frames.map { it.value("v2/TongueOut") }
            check(out.none { it >= .25f })
            results.putString("tongue", "peak=${out.max()} active=${out.count { it >= .25f }}")
        }
        results.putInt("uniqueFrames", pictures)
        check(pictures >= 110)
        val faces = frames.filter { it.detected(FaceFrame.FACE) }
        val left = frames.count { it.detected(FaceFrame.LEFT) }
        val right = frames.count { it.detected(FaceFrame.RIGHT) }
        val upper = frames.count { it.detected(FaceFrame.UPPER) }
        val all = frames.count { it.visible() == 15 }
        results.putString("motion", "frames=${frames.size} face=${faces.size} left=$left right=$right upper=$upper together=$all")
        check(faces.size >= 90 && upper >= 90 && left >= 20 && right >= 20 && all >= 10)
        // Ignore missing hands. Falling back to zero is not evidence of movement.
        fun span(key: String): Float {
            val observed = frames.mapNotNull { it.values()[key] }
            check(observed.size >= 10)
            return observed.max() - observed.min()
        }
        val ranges = listOf("v2/JawOpen", "v2/Head/Yaw", "v2/EyeClosedLeft", "v2/EyeClosedRight",
            "PocketOSC/Hand/Left/Grip",
            "PocketOSC/Hand/Right/Grip", "PocketOSC/Upper/Left/Raise", "PocketOSC/Upper/Right/Raise").map(::span)
        results.putString("motionRanges", ranges.joinToString(" ") { String.format(Locale.ROOT, "%.3f", it) })
        check(ranges.all { it > .01f })
        motionOsc(faces, results)
    }

    /** Separate decoding from delivery so a slow video seek cannot be mistaken for tracking loss. */
    private fun motionOsc(faces: List<FaceFrame>, results: Bundle) {
        val address = InetAddress.getByName("127.0.0.1")
        val failure = AtomicReference<String>()
        DatagramSocket(0, address).use { receiver ->
            receiver.soTimeout = 2000
            val packet = DatagramPacket(ByteArray(192), 192)
            fun readFace(): ByteBuffer {
                repeat(8) {
                    packet.length = packet.data.size
                    receiver.receive(packet)
                    val path = String(packet.data, 0, packet.data.indexOf(0), Charsets.US_ASCII)
                    if (path == "/tracking/face/v1") {
                        val data = ByteBuffer.wrap(packet.data, 0, packet.length)
                        check(packet.length == 132 && data.getInt(24) == 102)
                        return data
                    }
                    check(path == "/tracking/eye/CenterPitchYaw" || path == "/tracking/eye/EyesClosedAmount")
                }
                error("No native face packet")
            }
            val options = FaceOutput.Options(true, false, false, false)
            FaceOutput("127.0.0.1", receiver.localPort, options, failure::set).use { output ->
                val jaws = mutableSetOf<Int>()
                for (frame in faces) {
                    output.submit(frame, 0)
                    val data = readFace()
                    val jaw = data.get(28 + 36).toInt() and 255
                    check(jaw == Math.round(frame.value("v2/JawOpen") * 255))
                    check((data.get(28 + 9).toInt() and 255) == Math.round(frame.value("v2/EyeClosedLeft") * 255))
                    jaws.add(jaw)
                }
                check(jaws.size >= 3)
                output.submit(FaceFrame.EMPTY, 0)
                val zero = readFace()
                check((28..131).all { zero.get(it).toInt() == 0 })
                output.submit(faces.maxBy { it.value("v2/JawOpen") }, 0)
                check((readFace().get(28 + 36).toInt() and 255) == jaws.max())
                results.putString("motionOsc", "native=${faces.size} jawLevels=${jaws.size} reset/recovery=PASS")
            }
            check(failure.get() == null)
        }
    }
}
