package io.pocketosc

import android.app.Instrumentation
import io.pocketosc.quest.SampleParser
import io.pocketosc.quest.sampleCommand
import java.io.File
import java.util.concurrent.TimeUnit

/** Run the production sampler under Android mksh with private files and a fake su function.
 * No actual device authorization, GPU or ADB service is involved. */
internal object GpuSamplingChecks {
    @JvmStatic fun run(test: Instrumentation) {
        val app = test.targetContext
        check(app.packageName == "io.pocketosc.check")
        val dir = File(app.cacheDir, "gpu-sampling")
        check(dir.mkdirs() || dir.isDirectory)
        try {
            File(dir, "stat").writeText("cpu 1 2 3 4 5 6 7 8\ncpu0 1 2 3 4 5 6 7 8\n")
            File(dir, "meminfo").writeText("MemTotal: 1000 kB\nMemAvailable: 300 kB\n")
            File(dir, "gpu_model").writeText("Fixture\n")
            val command = sampleCommand
                .replace("/sys/class/kgsl/kgsl-3d0/", "")
                .replace("/proc/stat", "stat").replace("/proc/meminfo", "meminfo")
                .replace("command -v su", "command -v fixture_su").replace("su -c ", "fixture_su -c ")
                .replace("while true; do", "count=6; while [ $((count--)) -gt 0 ]; do")
                .replace("sleep 1", "sleep 0.06")
            check(" su " !in command && "fixture_su -c " in command && "command -v fixture_su" in command)

            fun sample(pct: String, counters: String, fake: String?, attempts: Int): List<Int?> {
                File(dir, "gpu_busy_percentage").writeText(pct)
                File(dir, "gpubusy").writeText(counters)
                val calls = File(dir, "attempts").apply { writeText("") }
                val fixture = if (fake == null) "" else "fixture_su() { echo run >> attempts; $fake; }\n"
                val shell = ProcessBuilder("/system/bin/sh", "-c", fixture + command)
                    .directory(dir).redirectErrorStream(true).start()
                val log = try {
                    check(shell.waitFor(6, TimeUnit.SECONDS)) { "GPU reader blocked sampling" }
                    shell.inputStream.bufferedReader().use { it.readText() }
                } finally {
                    if (shell.isAlive) shell.destroyForcibly()
                }
                check(shell.exitValue() == 0 && calls.readLines().size == attempts) { log }
                val parser = SampleParser()
                val frames = log.split("\nEND\n").dropLast(1).map(parser::parse)
                check(frames.size == 6 && frames.all { it.hardware.cores == 1 && it.ram == 70 }) { log }
                check(log.lineSequence().count { it.startsWith("cpu=cpu ") } == frames.size) { log }
                if (frames.any { it.gpu == 73 }) {
                    check(frames.first().hardware.renderer.isEmpty() && frames.last().hardware.renderer == "Adreno") { log }
                }
                return frames.map { it.gpu }
            }
            val deny = "return 1"
            check(sample("0 %\n", "3 4\n", deny, 0).all { it == 0 })
            check(sample("100%", "", deny, 0).all { it == 100 })
            check(sample("101 %\n", "37 80\n", deny, 0).all { it == 46 })
            check(sample("", "1 0\n", null, 0).all { it == null })
            check(sample("denied\n", "91 90\n", deny, 1).all { it == null })
            check(sample("", "", "/system/bin/sh \"\$@\"", 1).all { it == null })
            File(dir, "gpu_model").writeText("")
            val delayed = sample("", "", "sleep 0.32; echo Adreno > gpu_model; echo '73 %' > root_pct; " +
                "/system/bin/sh -c \"\${2//gpu_busy_percentage/root_pct}\"", 1)
            check(delayed.first() == null && delayed.takeLast(2) == listOf(73, 73)) { "$delayed" }
            val lost = sample("", "", "echo ready:; read -r tick; echo 52", 1)
            check(lost.filterNotNull() == listOf(52) && lost.last() == null) { "$lost" }
            check(sample("", "", "echo ready:; read -r tick; sleep 0.35; echo 67", 1).all { it == null })
        } finally {
            dir.deleteRecursively()
        }
    }
}
