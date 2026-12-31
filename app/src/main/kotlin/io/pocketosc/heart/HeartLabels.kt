package io.pocketosc.heart

import android.os.Build
import io.pocketosc.R

internal fun HeartStatus.messageId(): Int? = when (this) {
    HeartStatus.IDLE -> R.string.heart_hint
    HeartStatus.UNSUPPORTED -> R.string.heart_unavailable
    HeartStatus.PERMISSION -> if (Build.VERSION.SDK_INT >= 31) R.string.heart_permission else R.string.heart_location
    HeartStatus.LOCATION_OFF -> R.string.heart_location
    HeartStatus.BLUETOOTH_OFF -> R.string.heart_off
    HeartStatus.SCANNING -> R.string.heart_scanning
    HeartStatus.EMPTY -> R.string.heart_empty
    HeartStatus.CHOOSE, HeartStatus.RECEIVING -> null
    HeartStatus.SCAN_FAILED -> R.string.heart_failed
    HeartStatus.CONNECTING -> R.string.quest_pending
    HeartStatus.WAITING -> R.string.heart_wait
    HeartStatus.LOST -> R.string.heart_lost
}
