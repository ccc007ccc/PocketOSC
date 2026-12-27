package io.pocketfbt

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.pocketfbt.pose.PoseModels
import io.pocketfbt.solve.PoseSolver.Smoothing

internal enum class Page(val title: String) { TEXT("OSC 文本"), QUEST("Quest 监控"), TRACKING("身体追踪"), SETTINGS("设置") }

internal class TrackingState {
    var cameraOpen by mutableStateOf(false)
    var ready by mutableStateOf(false)
    var active by mutableStateOf(false)
    var settingsNeeded by mutableStateOf(false)
    var intro by mutableStateOf("")
    var status by mutableStateOf("")
    var stats by mutableStateOf("")
    var approximate by mutableStateOf(false)
    var progress by mutableIntStateOf(0)
    var height by mutableStateOf("")
    var model by mutableStateOf(PoseModels.FULL)
    var points by mutableIntStateOf(5)
    var profile by mutableStateOf(Smoothing.STABLE)
    var lensIndex by mutableIntStateOf(0)
    var lenses by mutableStateOf(emptyList<String>())
    var page by mutableStateOf(Page.TEXT)
}
