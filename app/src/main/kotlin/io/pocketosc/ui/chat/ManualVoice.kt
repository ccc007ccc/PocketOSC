package io.pocketosc.ui.chat

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.chat.EDITOR_LIMIT
import io.pocketosc.chat.LiveSpeech
import io.pocketosc.chat.ManualDraft
import io.pocketosc.network.OscTarget
import io.pocketosc.translation.VoiceDictation
import io.pocketosc.translation.recentSpeech
import io.pocketosc.ui.Glyph
import io.pocketosc.ui.models.ModelFeature
import io.pocketosc.ui.models.setupModels
import io.pocketosc.ui.RoundButton
import io.pocketosc.ui.notice

internal enum class VoiceSendOption { LIVE, AUTO }

internal data class VoiceDeliverySettings(val target: OscTarget, val translate: Boolean, val language: String,
                                       val original: Boolean, val split: Boolean, val seconds: Int, val cycles: Int)

internal data class VoiceInputOptions(val live: Boolean, val auto: Boolean, val recording: Boolean,
                                      val toggle: (VoiceSendOption) -> Unit)

internal data class DictationTake(
    val recording: VoiceDictation,
    val draft: DictationDraft,
    val outbound: ManualDraft?,
    val live: LiveSpeech?,
    val auto: Boolean,
)

@Composable
internal fun ManualInputModeButton(voice: Boolean, enabled: Boolean, onClick: () -> Unit) {
    RoundButton(if (voice) Glyph.Keyboard else Glyph.Mic,
        stringResource(if (voice) R.string.chat_keys else R.string.chat_voice),
        active = voice, enabled = enabled, onClick = onClick)
}

@Composable
internal fun ManualDictationField(modifier: Modifier, tools: PocketSession, enabled: Boolean, test: VoiceDictation?,
                                  live: Boolean, auto: Boolean, notice: (String) -> Unit, finish: () -> Unit, cancel: () -> Unit,
                                  start: () -> Boolean) {
    val context = LocalContext.current
    val strings = LocalResources.current
    var requesting by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        requesting = false
        notice(strings.getString(if (allowed) R.string.chat_mic_ok else R.string.chat_mic_denied))
    }
    if (!tools.dictationReady && test == null) {
        val extension = tools.routes.extension(true) != null
        val setup = if (extension) io.pocketosc.ui.LocalOpenExtensions.current else setupModels(tools, ModelFeature.SPEECH)
        OutlinedButton(onClick = setup, enabled = enabled,
            modifier = modifier.heightIn(min = 48.dp),
            shape = RoundedCornerShape(18.dp)) {
            Text(stringResource(when {
                tools.offline.switching -> R.string.models_switching
                extension -> R.string.extensions_center
                tools.routes.peer(true) != null -> R.string.sharing_title
                else -> R.string.chat_get_voice
            }),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    } else HoldToSpeak(enabled && !requesting, test, start = {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requesting = true
            permission.launch(Manifest.permission.RECORD_AUDIO)
            false
        } else start()
    }, finish = finish, cancel = cancel, modifier = modifier, tag = "holdToDictate", height = 48.dp,
        live = live, auto = auto, online = tools.routes.cloud(true))
}

/** Freeze the text and caret at the start of capture. A remote edit also advances the draft revision. */
internal data class DictationDraft(val revision: Long, val text: String, val start: Int, val end: Int) {
    data class Write(val text: String, val cursor: Int, val clipped: Boolean = false)

    fun insert(currentRevision: Long, currentText: String, recognition: String): Write? {
        if (revision != currentRevision || text != currentText) return null
        var spoken = recognition.trim()
        if (spoken.isEmpty()) return null
        val first = minOf(start, end).coerceIn(0, text.length)
        val last = maxOf(start, end).coerceIn(first, text.length)
        val before = text.substring(0, first)
        val after = text.substring(last)
        // Keep ordinary word boundaries for Latin script without adding spaces to CJK text.
        val available = EDITOR_LIMIT - before.length - after.length
        val trailing = if (needsSpace(spoken.last(), after.firstOrNull())) " " else ""
        val clipped = spoken.length + trailing.length + (if (needsSpace(before.lastOrNull(), spoken.first())) 1 else 0) > available
        if (clipped) {
            spoken = recentSpeech(spoken, (available - trailing.length).coerceAtLeast(0))
            if (spoken.length + trailing.length == available && needsSpace(before.lastOrNull(), spoken.firstOrNull()))
                spoken = recentSpeech(spoken, (spoken.length - 1).coerceAtLeast(0))
            if (spoken.isBlank()) return null
        }
        val leading = if (needsSpace(before.lastOrNull(), spoken.first())) " " else ""
        return Write(before + leading + spoken + trailing + after, first + leading.length + spoken.length, clipped)
    }

    private fun needsSpace(left: Char?, right: Char?) = left != null && right != null &&
        westernWord(left) && westernWord(right)

    private fun westernWord(char: Char) = char in '0'..'9' ||
        Character.UnicodeScript.of(char.code) == Character.UnicodeScript.LATIN && char.isLetter()
}
