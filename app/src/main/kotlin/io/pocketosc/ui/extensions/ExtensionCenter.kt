package io.pocketosc.ui.extensions

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.extensions.ExtensionCapability
import io.pocketosc.extensions.ExtensionRecord
import io.pocketosc.extensions.ExtensionStatus
import io.pocketosc.ui.*

@Composable
internal fun ExtensionCenter(tools: PocketSession, close: () -> Unit) {
    PocketModal(close, ModalSize.CONTENT) { dismiss ->
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 10.dp, bottom = 9.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                GlyphTile(Glyph.Link, Color(0xff7963ce))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.extensions_center), style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold)
                    Note(stringResource(R.string.extensions_center_subtitle))
                }
                CloseExtensionCenter(dismiss)
            }
            val records = tools.extensions.installed
            if (records.isEmpty()) {
                EmptyExtensions()
            } else {
                SectionTitle(stringResource(R.string.extensions_installed))
                Group {
                    records.forEachIndexed { index, record ->
                        ExtensionRow(record)
                        if (index != records.lastIndex) RowDivider(true)
                    }
                }
            }
            SectionTitle(stringResource(R.string.extensions_capabilities))
            Group {
                ActionRow(stringResource(R.string.extensions_speech), icon = Glyph.Voice,
                    tint = Color(0xff3375cb), subtitle = stringResource(R.string.extensions_speech_help))
                RowDivider(true)
                ActionRow(stringResource(R.string.extensions_translation), icon = Glyph.Translate,
                    tint = Color(0xff00856e), subtitle = stringResource(R.string.extensions_translation_help))
                RowDivider(true)
                ActionRow(stringResource(R.string.extensions_import), icon = Glyph.Add,
                    tint = Color(0xffc56a20), subtitle = stringResource(R.string.extensions_import_help), enabled = false)
            }
            Box(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                Note(stringResource(R.string.extensions_phase_one))
            }
        }
    }
}

@Composable
private fun CloseExtensionCenter(close: () -> Unit) {
    RoundButton(Glyph.Close, stringResource(R.string.action_close), onClick = close)
}

@Composable
private fun EmptyExtensions() {
    Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 26.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Symbol(Glyph.Link, tint = MaterialTheme.colorScheme.primary, size = 42.dp)
            Text(stringResource(R.string.extensions_empty), style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold)
            Note(stringResource(R.string.extensions_empty_help))
        }
    }
}

@Composable
private fun ExtensionRow(record: ExtensionRecord) {
    val status = when (record.status) {
        ExtensionStatus.INSTALLED -> stringResource(R.string.extensions_status_installed)
        ExtensionStatus.DISABLED -> stringResource(R.string.extensions_status_disabled)
        ExtensionStatus.UNAVAILABLE -> stringResource(R.string.extensions_status_unavailable)
        ExtensionStatus.ERROR -> stringResource(R.string.extensions_status_error)
    }
    val speech = if (ExtensionCapability.SPEECH_RECOGNITION in record.manifest.capabilities)
        stringResource(R.string.extensions_speech) else null
    val translation = if (ExtensionCapability.TRANSLATION in record.manifest.capabilities)
        stringResource(R.string.extensions_translation) else null
    val capability = listOfNotNull(speech, translation).joinToString()
    ActionRow(record.manifest.name, subtitle = capability, value = status, icon = Glyph.Link,
        tint = if (record.status == ExtensionStatus.INSTALLED) Color(0xff00856e) else MaterialTheme.colorScheme.outline)
}
