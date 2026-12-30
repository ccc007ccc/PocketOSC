package io.pocketosc.ui.quest

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.pocketosc.AppSettings
import io.pocketosc.R
import io.pocketosc.heart.HeartMonitor
import io.pocketosc.heart.HeartStatus
import io.pocketosc.heart.heartPermissions
import io.pocketosc.ui.*

@Composable
internal fun HeartPanel(heart: HeartMonitor) {
    val context = LocalContext.current
    val device = LocalDevice.current
    DisposableEffect(heart) { onDispose { heart.leavePage() } }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        heart.scan() // Re-check the actual grants, including denials.
    }
    val message = when (heart.status) {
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
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GlyphTile(Glyph.Heart, Color(0xffc84064))
            Text(stringResource(R.string.heart_title), Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            Text("${heart.bpm ?: "—"} bpm", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        }
        heart.selected?.let { Note(it) }
        if (message != null) Note(stringResource(message))
        if (Build.VERSION.SDK_INT < 31 && heart.status == HeartStatus.IDLE) Note(stringResource(R.string.heart_location))
        if (heart.running || heart.devices.isNotEmpty()) Note(stringResource(R.string.heart_privacy))
        for (sensor in heart.devices) {
            OutlinedButton(onClick = { heart.connect(sensor) }, modifier = Modifier.fillMaxWidth()) {
                Text(sensor.label)
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                heart.running -> CompactAction(stringResource(R.string.heart_disconnect)) { heart.stop() }
                heart.scanning -> CompactAction(stringResource(R.string.heart_stop_scan)) { heart.finishScan() }
                heart.status != HeartStatus.UNSUPPORTED -> CompactAction(stringResource(R.string.heart_scan)) {
                    if (heart.needsPermission) {
                        permission.launch(heartPermissions)
                    } else heart.scan()
                }
            }
            if (heart.status == HeartStatus.PERMISSION) {
                CompactAction(stringResource(R.string.open_settings)) { AppSettings.show(context, device) }
            }
        }
    }
}
