package io.pocketosc

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.pocketosc.pose.PoseModels
import io.pocketosc.solve.PoseSolver.Smoothing

internal enum class Page(val label: Int, val heading: Int, val glyph: Glyph) {
    TEXT(R.string.nav_chat, R.string.heading_chat, Glyph.Chat),
    CAPTIONS(R.string.nav_voice, R.string.heading_voice, Glyph.Voice),
    QUEST(R.string.nav_monitor, R.string.heading_monitor, Glyph.Quest),
    TRACKING(R.string.nav_tracking, R.string.heading_tracking, Glyph.Body),
    SETTINGS(R.string.nav_settings, R.string.heading_settings, Glyph.Settings)
}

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
