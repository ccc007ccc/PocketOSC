package io.pocketosc

import android.app.Instrumentation
import android.content.Context
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import io.pocketosc.pose.PoseModels
import io.pocketosc.translation.GgufDevice
import io.pocketosc.translation.SpeechBackend
import io.pocketosc.translation.TextModel
import io.pocketosc.ui.models.modelName
import io.pocketosc.web.webRequest
import org.json.JSONObject

/** Real button presses, isolated preferences, public samples and no camera, microphone or network. */
@RequiresApi(29)
internal class BenchmarkChecks(
    private val test: Instrumentation,
    private val activity: MainActivity,
    private val picker: TestDocumentPicker,
    private val window: () -> AccessibilityNodeInfo?,
    private val click: (String) -> Unit,
    private val capture: (String) -> Unit,
) {
    private val tools = activity.tools
    private val models = tools.offline
    private val speech = SpeechBackend.entries.filter(models::backendReady)
    private val text = TextModel.entries.filter(models::textReady)
    private val poses = PoseModels.values().filter(tools.models::ready)
    private val settings = activity.getSharedPreferences(tools.name, Context.MODE_PRIVATE)
    private fun selection() = listOf(models.speechBackend, models.speechDevice, models.textModel, models.textDevice,
        tools.routes.speech, tools.routes.translation, tools.ui.model, tools.chat.input,
        settings.all.filterKeys { it in setOf("speechBackend", "speechDevice", "textModel", "textDevice", "model") })
    private val initial = selection()

    private fun find(node: AccessibilityNodeInfo? = window(), match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (node == null || node.packageName != activity.packageName) return null
        if (node.isVisibleToUser && match(node)) return node
        for (i in 0 until node.childCount) find(node.getChild(i), match)?.let { return it }
        return null
    }

    private fun visible(label: String) = find { it.text?.toString() == label || it.contentDescription?.toString() == label } != null

    private fun await(label: String, timeout: Long = 7_000L, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeout
        while (!condition()) {
            check(SystemClock.uptimeMillis() < end) {
                val screen = mutableListOf<String>()
                find { node -> node.text?.let { screen.add(it.toString()) }; false }
                "Timeout at $label, busy=${tools.benchmarkRunning}, visible=$screen"
            }
            SystemClock.sleep(55)
        }
    }

    private fun scroll(forward: Boolean): Boolean {
        val direction = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        val scroller = find { node -> node.isScrollable && node.actionList.any { it.id == direction } } ?: return false
        if (!scroller.performAction(direction)) return false
        SystemClock.sleep(480)
        return true
    }

    private fun reveal(label: String) {
        if (visible(label)) return
        for (forward in listOf(true, false)) for (i in 1..4) {
            if (!scroll(forward)) break
            if (visible(label)) return
        }
        await(label) { visible(label) }
    }

    private fun select(label: String) {
        reveal(label)
        click(label)
        SystemClock.sleep(390)
    }

    private fun unchanged() {
        test.runOnMainSync {
            check(selection() == initial) { "The performance sheet changed normal model choices" }
            check(!tools.benchmarkRunning && !tools.ui.active && !tools.ui.cameraOpen)
            check(tools.dictation == null && tools.voice == null && !tools.chat.locked)
        }
    }

    private fun measure(name: String, pair: Boolean = false) {
        val done = if (pair) "识别到译文" else "测试结果"
        reveal("开始测试")
        click("开始测试")
        await(name, 180_000L) {
            !tools.benchmarkRunning && (visible("重新测试") || visible(activity.getString(R.string.bench_error)) ||
                visible(activity.getString(R.string.bench_no_pose)))
        }
        SystemClock.sleep(500)
        capture(name)
        check(visible("重新测试")) { "No valid result for $name" }
        reveal(done)
        check(visible("后三轮中位"))
        unchanged()
    }

    private fun speechName(model: SpeechBackend) = tools.modelName(model.component) + when {
        model.gguf -> " · GGUF"
        model.qnn -> " · QNN"
        else -> ""
    }

    private fun language() {
        check(speech.isNotEmpty() || text.isNotEmpty())
        val accelerated = if (GgufDevice.HEXAGON in models.readyDevices) "NPU" else "CPU"
        for (model in speech) {
            select(speechName(model))
            check(!visible("文字翻译") && !visible("组合测试"))
            if (model.gguf && accelerated == "NPU") select("语音识别 · NPU")
            measure("speech-${model.name}")
            check(!visible("文字翻译"))
            if (model.gguf && accelerated == "NPU") check(find { it.text?.contains("Hexagon") == true } != null)
            select("返回")
        }
        for (model in text) {
            select(tools.modelName(model.component))
            check(!visible("语音识别") && !visible("组合测试"))
            val gpu = model == TextModel.LIGHT && GgufDevice.VULKAN in models.devices
            if (gpu) select("文字翻译 · GPU")
            measure("text-${model.name}")
            check(!visible("语音识别"))
            if (gpu) {
                check(find { it.text?.contains("Adreno") == true || it.text?.contains("Mali") == true } != null ||
                    android.os.Build.MODEL != "PJZ110")
                select("文字翻译 · CPU")
                check(visible("开始测试") && !visible("测试结果"))
                select("文字翻译 · GPU")
                check(visible("测试结果"))
            }
            select("返回")
        }
        if (speech.isEmpty() || text.isEmpty()) check(!visible("组合测试"))
        capture("language-summary")
    }

    private fun pair() {
        check(speech.size >= 2 && text.size >= 2)
        select("组合测试")
        val other = speech.firstOrNull { it != models.speechBackend && it.qnn } ?: speech.first { it != models.speechBackend }
        select(speechName(models.speechBackend))
        capture("choose-speech")
        select(speechName(other))
        select(tools.modelName(models.textModel.component))
        capture("choose-text")
        val translation = text.first { it != models.textModel }
        select(tools.modelName(translation.component))
        if (GgufDevice.HEXAGON in models.readyDevices) select("文字翻译 · NPU")
        check(visible(speechName(other)) && visible(tools.modelName(translation.component)))
        capture("combination")
        measure("pair", pair = true)
        if (GgufDevice.HEXAGON in models.readyDevices) check(find { it.text?.startsWith("文字翻译 · Hexagon") == true } != null)
        select("返回")
    }

    private fun cancel() {
        select(tools.modelName(text.first().component))
        click("开始测试")
        await("Start") { tools.benchmarkRunning && visible("取消测试") }
        test.runOnMainSync {
            check(tools.benchmarkRunning)
            check(!tools.useLocalModel(null, text.first(), GgufDevice.CPU))
            check(tools.webRequest(JSONObject().put("action", "model").put("index", 0)).has("error"))
        }
        click("取消测试")
        await("Cancellation", 90_000L) { !tools.benchmarkRunning && visible("测试已取消。") }
        check(!visible("测试结果"))
        unchanged()
        measure("retry-after-cancel")
        select("返回")
    }

    private fun tracking() {
        check(poses.isNotEmpty())
        select(poses.first().label)
        check(visible("选择全身照"))
        click("选择全身照")
        await("Cancel photo picker") { picker.launches == 1 && visible("选择全身照") }
        fun rejected(id: Int) {
            select("选择全身照")
            click("开始测试")
            await("Photo error", 30_000L) { visible(activity.getString(id)) }
            check(!visible("测试结果"))
            unchanged()
        }
        picker.image(corrupt = true) { rejected(R.string.bench_image_error) }
        picker.image(blank = true) { rejected(R.string.bench_no_pose) }
        picker.image {
            select("已选照片 · 更换")
            for ((i, model) in poses.withIndex()) {
                if (i != 0) select(model.label)
                check(visible("已选照片 · 更换"))
                measure("tracking-${model.name}")
                check(find { it.text?.startsWith("末轮可见关节 ") == true } != null)
                select("返回")
            }
            check(picker.launches == 4)
        }
        capture("tracking-summary")
    }

    /** The fixture window is 320 dp wide, including its dialogs. No inference here. */
    fun localized(theme: String) {
        val back = activity.getString(R.string.action_back)
        val start = activity.getString(R.string.bench_start)
        capture("$theme-list")
        text.firstOrNull()?.let {
            select(tools.modelName(it.component))
            reveal(start)
            capture("$theme-translation")
            select(back)
        }
        poses.firstOrNull()?.let {
            select(it.label)
            reveal(activity.getString(R.string.bench_image))
            capture("$theme-tracking")
            select(back)
        }
        if (speech.isNotEmpty() && text.isNotEmpty()) {
            select(activity.getString(R.string.bench_pair))
            reveal(start)
            capture("$theme-pair")
            select(back)
        }
        unchanged()
    }

    fun run(mode: String) {
        check(activity.packageName == "io.pocketosc.check")
        capture("catalog-$mode")
        when (mode) {
            "addon" -> {
                val addon = checkNotNull(models.npuDownloadId)
                check(!models.npuReady)
                select(tools.modelName(text.first().component))
                select("文字翻译 · NPU")
                await("NPU add-on") { visible(tools.components.catalog[addon].title) && visible("下载") }
                capture("npu-addon")
                select("返回")
                await("Return to benchmark") { visible("开始测试") }
                check(tools.components.requested.isEmpty() && !models.npuReady)
                unchanged()
                select("返回")
            }
            "language" -> language()
            "pair" -> pair()
            "tracking" -> tracking()
            "cancel" -> cancel()
            else -> error("Unknown benchmark check mode")
        }
        unchanged()
    }
}
