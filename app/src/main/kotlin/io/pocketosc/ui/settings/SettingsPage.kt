package io.pocketosc.ui.settings

import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.pocketosc.BuildConfig
import io.pocketosc.MainActivity
import io.pocketosc.Page
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.i18n.LocalePreferences
import io.pocketosc.ui.ActionRow
import io.pocketosc.ui.ChoiceRow
import io.pocketosc.ui.Glyph
import io.pocketosc.ui.Group
import io.pocketosc.ui.LocalGlass
import io.pocketosc.ui.LocalOpenModels
import io.pocketosc.ui.LocalOpenExtensions
import io.pocketosc.ui.LocalOpenPhrases
import io.pocketosc.ui.ModelSection
import io.pocketosc.ui.Note
import io.pocketosc.ui.PocketSheet
import io.pocketosc.ui.RowDivider
import io.pocketosc.ui.SectionTitle
import io.pocketosc.ui.Segments
import io.pocketosc.ui.Symbol
import io.pocketosc.ui.ToggleRow
import io.pocketosc.ui.ToolColumn
import io.pocketosc.ui.chat.IntervalMenu
import io.pocketosc.ui.chat.TranslationDialog
import io.pocketosc.ui.models.ServiceSelection
import io.pocketosc.ui.models.SharingRow
import io.pocketosc.ui.models.SharedModels
import io.pocketosc.ui.models.LocalModelRequest
import io.pocketosc.ui.models.taskLabel
import io.pocketosc.ui.models.OfflinePerformanceDialog
import io.pocketosc.ui.models.OfflineWarmupSettings
import io.pocketosc.ui.notice
import io.pocketosc.ui.quest.BackgroundHelp
import io.pocketosc.updates.REPOSITORY

private enum class SettingsCard { LANGUAGE, TRANSLATION, SERVICES, SHARING, WARMUP, PERFORMANCE, ABOUT, CREDITS }

@Composable
internal fun rememberOpenLink(): (String) -> Unit {
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    return { url ->
        try { uri.openUri(url) }
        catch (_: IllegalArgumentException) { Toast.makeText(context, R.string.no_browser, Toast.LENGTH_SHORT).show() }
        catch (_: SecurityException) { Toast.makeText(context, R.string.no_browser, Toast.LENGTH_SHORT).show() }
    }
}

@Composable
internal fun SettingsPage(tools: PocketSession, wide: Boolean, openTarget: () -> Unit, openWeb: () -> Unit,
                          protectScreen: () -> Unit) {
    val activity = LocalActivity.current as MainActivity
    val chat = tools.chat
    val models = LocalOpenModels.current
    val extensions = LocalOpenExtensions.current
    val requestModel = LocalModelRequest.current
    val phrases = LocalOpenPhrases.current
    val enabled = tools.ui.page == Page.SETTINGS
    var card by rememberSaveable(enabled) { mutableStateOf<SettingsCard?>(null) }
    val close = { card = null }
    val blue = Color(0xff3375cb)
    val lilac = Color(0xff7963ce)
    val orange = Color(0xffc56a20)
    val language = LocalePreferences.selected(activity)
    val choices = LocalePreferences.options(activity)
    val link = rememberOpenLink()
    val updateAvailable = tools.settingsNotices.contains(UPDATE_NOTICE)
    // Do not save this flag. A restored screen must never start a network check.
    var updates by remember(enabled) { mutableStateOf(false) }

    val services: @Composable () -> Unit = {
        Group {
            ActionRow(stringResource(R.string.screen_protection), subtitle = stringResource(R.string.screen_protection_help),
                icon = Glyph.Screen, tint = Color(0xff313b49), onClick = protectScreen)
        }
        SectionTitle(stringResource(R.string.preferences))
        Group {
            ActionRow(stringResource(R.string.chat_phrase), value = tools.phrases.items.size.toString(),
                icon = Glyph.Phrases, tint = orange, onClick = phrases)
            RowDivider(true)
            ActionRow(stringResource(R.string.chat_language), value = notice(chat.translationLabel),
                icon = Glyph.Translate, tint = blue, onClick = { card = SettingsCard.TRANSLATION })
            RowDivider(true)
            ToggleRow(stringResource(R.string.chat_sound), chat.input.sound, icon = Glyph.Sound, enabled = !chat.locked) {
                chat.edit(chat.input.copy(sound = it))
            }
            RowDivider(true)
            ActionRow(stringResource(R.string.repeat_interval), icon = Glyph.Clock, tint = lilac,
                enabled = !chat.locked) { IntervalMenu(chat) }
        }
        if (chat.locked) Note(stringResource(R.string.preferences_locked))
        SectionTitle(stringResource(R.string.models_routes_settings))
        Group {
            ActionRow(stringResource(R.string.models_center), icon = Glyph.Models, value = taskLabel(tools, true),
                onClick = { models(ModelSection.VOICE) })
            RowDivider(true)
            ActionRow(stringResource(R.string.extensions_center), icon = Glyph.Link,
                subtitle = stringResource(R.string.extensions_center_subtitle), onClick = extensions,
                notice = tools.settingsNotices.contains(EXTENSION_UPDATE_NOTICE))
            RowDivider(true)
            ActionRow(stringResource(R.string.models_processing), icon = Glyph.Web, tint = blue,
                value = stringResource(when {
                    tools.extensionRoutes.hasSelection -> R.string.extensions_center
                    tools.routes.shared -> R.string.sharing_title
                    tools.routes.online -> R.string.models_remote
                    else -> R.string.models_local
                }),
                subtitle = stringResource(R.string.online_accounts), onClick = { card = SettingsCard.SERVICES })
            RowDivider(true)
            SharingRow(tools) { card = SettingsCard.SHARING }
            RowDivider(true)
            ActionRow(stringResource(R.string.warmup_title), icon = Glyph.Bolt, tint = orange,
                onClick = { card = SettingsCard.WARMUP })
            RowDivider(true)
            ActionRow(stringResource(R.string.bench_title), icon = Glyph.Chart, tint = lilac,
                onClick = { card = SettingsCard.PERFORMANCE })
        }
    }
    val app: @Composable () -> Unit = {
        SectionTitle(stringResource(R.string.theme_section))
        Group {
            ActionRow(stringResource(R.string.system_language), icon = Glyph.Web, value = choices[language].orEmpty(),
                tint = blue, onClick = { card = SettingsCard.LANGUAGE })
            RowDivider(true)
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                Text(stringResource(R.string.system_theme), fontWeight = FontWeight.Medium)
                val modes = listOf("system", "light", "dark")
                Segments(listOf(stringResource(R.string.theme_follow), stringResource(R.string.theme_light),
                    stringResource(R.string.theme_dark)), modes.indexOf(tools.appearance).coerceAtLeast(0)) {
                    tools.setAppearance(modes[it])
                }
            }
            if (LocalGlass.current) {
                RowDivider()
                ToggleRow(stringResource(R.string.reduce_glass), tools.reduceGlass,
                    stringResource(R.string.glass_hint)) { tools.setAppearance(reduce = it) }
            }
        }
        SectionTitle(stringResource(R.string.devices))
        Group {
            ActionRow(stringResource(R.string.osc_target), icon = Glyph.Target,
                subtitle = notice(tools.osc.target.label), onClick = openTarget)
            RowDivider(true)
            ActionRow(stringResource(R.string.web_control), icon = Glyph.Web, tint = blue,
                value = stringResource(if (tools.webInfo.isNotBlank() && tools.remote.enabled()) R.string.status_enabled
                    else R.string.status_disabled), onClick = openWeb)
        }
        BackgroundHelp()
        Group {
            ActionRow(stringResource(R.string.update_check), icon = Glyph.Refresh, tint = blue,
                value = "GitHub", notice = updateAvailable, onClick = { updates = true })
            RowDivider(true)
            ActionRow(stringResource(R.string.app_info), icon = Glyph.Info, tint = Color(0xff68778a),
                value = BuildConfig.VERSION_NAME, onClick = { card = SettingsCard.ABOUT })
        }
    }
    if (wide) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        ToolColumn(Modifier.weight(1f)) { services() }
        ToolColumn(Modifier.weight(1f)) { app() }
    } else ToolColumn(Modifier.fillMaxWidth()) { services(); app() }

    if (updates) UpdateSheet(activity) { updates = false }
    else when (card) {
        SettingsCard.LANGUAGE -> PocketSheet(stringResource(R.string.system_language), close) {
            Group(Modifier.selectableGroup()) {
                for ((tag, label) in choices) {
                    if (tag.isNotEmpty()) RowDivider()
                    ChoiceRow(label, language == tag) {
                        close()
                        LocalePreferences.select(activity, tag)
                    }
                }
            }
        }
        SettingsCard.TRANSLATION -> TranslationDialog(tools, close)
        SettingsCard.SHARING -> SharedModels(tools, close)
        SettingsCard.SERVICES -> ServiceSelection(tools, requestModel, close)
        SettingsCard.WARMUP -> PocketSheet(stringResource(R.string.warmup_title), close) { OfflineWarmupSettings(tools, close) }
        SettingsCard.PERFORMANCE -> OfflinePerformanceDialog(tools, close = close)
        SettingsCard.ABOUT -> PocketSheet(stringResource(R.string.app_info), close) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Symbol(Glyph.Voice, tint = MaterialTheme.colorScheme.primary, size = 46.dp)
                    Text("PocketOSC", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Note(BuildConfig.VERSION_NAME)
                }
            }
            Group {
                ActionRow(stringResource(R.string.update_check), value = "GitHub", notice = updateAvailable,
                    onClick = { updates = true })
                RowDivider()
                for ((title, url) in listOf(R.string.project to "", R.string.releases to "/releases",
                    R.string.issues to "/issues")) {
                    ActionRow(stringResource(title), onClick = { link(REPOSITORY + url) })
                    RowDivider()
                }
                ActionRow(stringResource(R.string.source_credits), onClick = { card = SettingsCard.CREDITS })
            }
        }
        SettingsCard.CREDITS -> PocketSheet(stringResource(R.string.source_credits), { card = SettingsCard.ABOUT }) {
            val text = remember { activity.assets.open("THIRD_PARTY_NOTICES.txt").bufferedReader().use { it.readText() } }
            QnnLicenseLink()
            SelectionContainer { Text(text, style = MaterialTheme.typography.bodySmall) }
        }
        null -> Unit
    }
}
