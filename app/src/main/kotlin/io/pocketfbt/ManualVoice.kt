package io.pocketfbt

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.pocketfbt.translation.VoiceDictation

internal enum class VoiceSendOption { LIVE, AUTO }

internal data class VoiceDeliverySettings(val target: OscTarget, val translate: Boolean, val language: String, val original: Boolean)

internal data class VoiceInputOptions(val live: Boolean, val auto: Boolean, val recording: Boolean,
                                      val toggle: (VoiceSendOption) -> Unit)

internal data class DictationTake(
    val recording: VoiceDictation,
    val draft: DictationDraft,
    val outbound: ManualDraft?,
    val live: ChatSession.SpeechPublication?,
    val auto: Boolean,
)

@Composable
internal fun ManualInputModeButton(voice: Boolean, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp)) {
        Icon(painterResource(if (voice) R.drawable.ic_keyboard else R.drawable.ic_microphone),
            if (voice) "切换到键盘" else "切换到语音输入", Modifier.size(24.dp))
    }
}

@Composable
internal fun ManualDictationField(modifier: Modifier, tools: PocketSession, enabled: Boolean, test: VoiceDictation?,
                                  notice: (String) -> Unit, finish: () -> Unit, cancel: () -> Unit,
                                  start: () -> Boolean) {
    val context = LocalContext.current
    var requesting by remember { mutableStateOf(false) }
    var models by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        requesting = false
        notice(if (allowed) "已授权麦克风，请重新按住说话。" else "未获麦克风权限，可在系统设置中允许。")
    }
    if (models) SpeechModelsDialog(tools) { models = false }
    if (!tools.dictationReady && test == null) {
        OutlinedButton(onClick = { models = true }, enabled = enabled, modifier = modifier.heightIn(min = 54.dp),
            shape = RoundedCornerShape(18.dp)) { Text("离线语音模型", maxLines = 1, overflow = TextOverflow.Ellipsis) }
    } else HoldToSpeak(enabled && !requesting, test, start = {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requesting = true
            permission.launch(Manifest.permission.RECORD_AUDIO)
            false
        } else start()
    }, finish = finish, cancel = cancel, modifier = modifier, tag = "holdToDictate", height = 54.dp)
}

/** Freeze the text and caret at the start of capture. A remote edit also advances the draft revision. */
internal data class DictationDraft(val revision: Long, val text: String, val start: Int, val end: Int) {
    data class Write(val text: String, val cursor: Int)

    fun insert(currentRevision: Long, currentText: String, recognition: String): Write? {
        if (revision != currentRevision || text != currentText) return null
        val spoken = recognition.trim()
        if (spoken.isEmpty()) return null
        val first = minOf(start, end).coerceIn(0, text.length)
        val last = maxOf(start, end).coerceIn(first, text.length)
        val before = text.substring(0, first)
        val after = text.substring(last)
        // Keep ordinary word boundaries for Latin script without adding spaces to CJK text.
        val leading = if (needsSpace(before.lastOrNull(), spoken.first())) " " else ""
        val trailing = if (needsSpace(spoken.last(), after.firstOrNull())) " " else ""
        return Write(before + leading + spoken + trailing + after, first + leading.length + spoken.length)
    }

    private fun needsSpace(left: Char?, right: Char?) = left != null && right != null &&
        westernWord(left) && westernWord(right)

    private fun westernWord(char: Char) = char in '0'..'9' ||
        Character.UnicodeScript.of(char.code) == Character.UnicodeScript.LATIN && char.isLetter()
}
