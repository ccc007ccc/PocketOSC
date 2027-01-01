package io.pocketosc

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.pocketosc.pose.PoseModels
import io.pocketosc.pose.FaceDevices
import io.pocketosc.pose.FACE_MODEL
import io.pocketosc.pose.FACE_LABEL
import io.pocketosc.pose.GLR_MODEL
import io.pocketosc.pose.GLR_LABEL
import io.pocketosc.pose.componentId
import io.pocketosc.core.FaceFrame
import io.pocketosc.solve.FaceCalibration
import io.pocketosc.core.TrackerSelection
import io.pocketosc.solve.PoseSolver.Smoothing

internal enum class Page(val label: Int, val heading: Int) {
    TEXT(R.string.nav_chat, R.string.heading_chat),
    CAPTIONS(R.string.nav_voice, R.string.heading_voice),
    QUEST(R.string.nav_monitor, R.string.heading_monitor),
    TRACKING(R.string.nav_tracking, R.string.heading_tracking),
    SETTINGS(R.string.nav_settings, R.string.heading_settings)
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
    var faceMode by mutableStateOf(false)
    var enhancedFace by mutableStateOf(false)
    var faceBackend by mutableStateOf("")
    var faceDevices by mutableStateOf(FaceDevices())
    val faceModel get() = if (enhancedFace) GLR_MODEL else FACE_MODEL
    val faceLabel get() = if (enhancedFace) GLR_LABEL else FACE_LABEL
    var faceHands by mutableStateOf(true)
    var faceUpper by mutableStateOf(true)
    var nativeFace by mutableStateOf(true)
    var avatarFace by mutableStateOf<Boolean?>(null)
    var expressions by mutableStateOf(false)
    var faceFrame by mutableStateOf(FaceFrame.EMPTY)
    var neutral by mutableStateOf(FaceCalibration.State.OFF)
    var neutralProgress by mutableIntStateOf(0)
    val cameraModel get() = if (faceMode) faceModel else model.componentId
    var model by mutableStateOf(PoseModels.FULL)
    // A preset never overwrites the last custom layout.
    var points by mutableIntStateOf(5)
    var customMask by mutableIntStateOf(TrackerSelection.preset(5).mask())
    val selection get() = if (points == 0) TrackerSelection(customMask) else TrackerSelection.preset(points)
    var profile by mutableStateOf(Smoothing.STABLE)
    var lensIndex by mutableIntStateOf(0)
    var lenses by mutableStateOf(emptyList<String>())
    var page by mutableStateOf(Page.TEXT)
}
