package io.pocketosc.ui.quest

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.pocketosc.AppSettings
import io.pocketosc.DeviceProfile
import io.pocketosc.MainActivity
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.ui.PocketAlert

/** Explain optional background settings once. */
@Composable
internal fun BackgroundSetupPrompt(activity: MainActivity, tools: PocketSession) {
    var visible by remember(activity) {
        mutableStateOf(!tools.backgroundSettingsPromptSeen)
    }
    if (!visible) return

    val device = activity.deviceProfile
    val finish = {
        tools.markBackgroundSettingsPromptSeen()
        visible = false
    }
    PocketAlert(
        onDismissRequest = finish,
        title = {
            Text(stringResource(when (device) {
                DeviceProfile.QUEST -> R.string.bg_quest_title
                DeviceProfile.PICO -> R.string.bg_pico_title
                else -> R.string.bg_first_title
            }))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (device == DeviceProfile.QUEST) {
                    Text(stringResource(R.string.bg_quest_steps))
                    Text(stringResource(R.string.bg_quest_permissions))
                } else if (device == DeviceProfile.PICO) {
                    Text(stringResource(R.string.bg_pico_steps))
                    Text(stringResource(R.string.bg_pico_permissions))
                } else {
                    Text(stringResource(R.string.bg_first_steps))
                    Text(stringResource(R.string.bg_battery))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = finish) {
                Text(stringResource(R.string.bg_later))
            }
        },
        confirmButton = {
            TextButton(onClick = {
                finish()
                AppSettings.show(activity, device)
            }) {
                Text(stringResource(if (device == DeviceProfile.QUEST)
                    R.string.bg_android_settings else R.string.open_settings))
            }
        }
    )
}
