package io.pocketfbt

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.activity.compose.BackHandler
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.pocketfbt.translation.MicSignal
import java.net.Inet4Address

@Composable
internal fun MicCheckPage(tools: PocketSession, openTarget: () -> Unit, network: NetworkAccess, back: () -> Unit) {
    val probe = tools.micProbe
    val device = tools.osc.target
    val peer = device.endpoint?.address as? Inet4Address
    val source = tools.discovery.devices.singleOrNull { it.target == device }
    BackHandler(enabled = tools.ui.page == Page.TEXT, onBack = back)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(top = LocalToolHeaderInset.current, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TextButton(onClick = back) { Text("返回语音翻译") }
        Panel {
            Text("语音翻译 · 检查开麦", style = MaterialTheme.typography.titleMedium)
            Note("只接收游戏的开关麦信号。检查期间不会打开手机麦克风、调用模型或发送聊天消息。请保持应用在前台。")
            Text("OSC 目标  " + device.label)
            source?.let { Note(it.name + (it.queryPort?.let { port -> " · 游戏 OSCQuery TCP $port" } ?: "")) }
            if (peer == null) OutlinedButton(onClick = openTarget) { Text("设置 VRChat 设备地址") }
            else if (probe.running) OutlinedButton(onClick = probe::stop) { Text("停止检查") }
            else Button(onClick = {
                network.request(notifications = false) {
                    if (tools.osc.target == device && tools.screen != null && tools.lanGranted &&
                        (source == null || source in tools.discovery.devices)) probe.start(peer, source)
                }
            }) { Text("检查开麦") }
            if (probe.info.isNotEmpty()) Note(probe.info, error = !probe.running)
        }
        Panel {
            Text("最近一次回传", style = MaterialTheme.typography.titleMedium)
            Text(probe.lastSignal?.label ?: "尚未收到开关麦信号",
                Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            probe.ports?.let { (address, udp, tcp) ->
                Note("手机 $address · OSC UDP $udp · OSCQuery TCP $tcp")
                Note("请确认 VRChat 已启用 OSC，且两台设备在同一可信局域网。只接受选定目标 IP 的数据。")
            }
            probe.readings.asReversed().forEach { (event, ms) -> Note("+$ms ms  " + event.label) }
        }
    }
}

private val MicSignal.label get() = when (this) {
    MicSignal.MUTED -> "游戏已关麦"
    MicSignal.OPEN -> "游戏已开麦"
    MicSignal.AVATAR_CHANGED -> "已换装 · 等待新信号"
}
