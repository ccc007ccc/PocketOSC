package io.pocketosc.ui.chat

import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.translation.mtLanguages
import io.pocketosc.ui.ActionRow
import io.pocketosc.ui.ChoiceRow
import io.pocketosc.ui.Glyph
import io.pocketosc.ui.Group
import io.pocketosc.ui.LocalOpenModels
import io.pocketosc.ui.ModelSection
import io.pocketosc.ui.Note
import io.pocketosc.ui.PocketSheet
import io.pocketosc.ui.PrimaryAction
import io.pocketosc.ui.RowDivider
import io.pocketosc.ui.SectionTitle
import io.pocketosc.ui.ToggleRow
import io.pocketosc.ui.models.ModelFeature
import io.pocketosc.ui.models.setupModels
import io.pocketosc.ui.models.SharedModels
import io.pocketosc.ui.models.SharingRow
import io.pocketosc.ui.models.taskLabel
import io.pocketosc.ui.notice

/** Controls only for the chat composer. Continuous captions use their own target list. */
@Composable
internal fun TranslationDialog(tools: PocketSession, close: () -> Unit) {
    var sharing by remember { mutableStateOf(false) }
    val chat = tools.chat
    val models = LocalOpenModels.current
    val extensions = io.pocketosc.ui.LocalOpenExtensions.current
    val extension = tools.routes.extension(false)
    val enabled = !chat.locked && !chat.live && !chat.composing && tools.dictation?.busy != true
    PocketSheet(stringResource(R.string.chat_language), close) {
        if (tools.routes.cloud(false)) Note(stringResource(R.string.translation_online, taskLabel(tools, false)))
        else if (extension != null) Note(taskLabel(tools, false))
        else if (tools.routes.peer(false) != null) Note(stringResource(
            if (chat.translationReady) R.string.sharing_text else R.string.sharing_lost))
        else Note(stringResource(R.string.translation_explain))
        if (chat.translationReady) Group {
            ToggleRow(stringResource(R.string.translation_on), chat.translate, icon = Glyph.Translate, enabled = enabled,
                onChange = chat::enableTranslation)
            RowDivider(icon = true)
            ActionRow(stringResource(R.string.warm_mt), value = taskLabel(tools, false), icon = Glyph.Models,
                onClick = { close(); if (extension != null) extensions() else models(ModelSection.VOICE) })
        } else if (extension != null) {
            PrimaryAction(stringResource(R.string.extensions_center), icon = Glyph.Link) { close(); extensions() }
        } else if (tools.routes.peer(false) != null) {
            Group { SharingRow(tools) { sharing = true } }
        } else {
            val switching = tools.offline.switching
            PrimaryAction(stringResource(if (switching) R.string.models_switching else R.string.translation_needed),
                icon = if (switching) Glyph.Models else Glyph.Download,
                action = setupModels(tools, ModelFeature.TEXT, close))
        }
        SectionTitle(stringResource(R.string.translation_target))
        Group(Modifier.selectableGroup()) {
            for ((code, label) in mtLanguages) {
                if (code != mtLanguages.keys.first()) RowDivider()
                ChoiceRow(notice(label), chat.translationLanguage == code, enabled) {
                    chat.configureTranslation(code, chat.showOriginal)
                }
            }
        }
        Group {
            ToggleRow(stringResource(R.string.translation_original), chat.showOriginal, enabled = enabled) {
                chat.configureTranslation(chat.translationLanguage, it)
            }
        }
        if (!enabled) Note(stringResource(R.string.translation_live))
    }
    if (sharing) SharedModels(tools) { sharing = false }
}
