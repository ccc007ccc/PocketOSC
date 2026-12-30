package io.pocketosc.ui.extensions

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import java.util.Locale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.pocketosc.BuildConfig
import io.pocketosc.PocketSession
import io.pocketosc.R
import io.pocketosc.extensions.*
import io.pocketosc.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ExtensionCatalogState(
    private val repository: ExtensionIndexRepository,
    private val scope: CoroutineScope,
) {
    var url by mutableStateOf("")
    var sources by mutableStateOf(emptyList<String>())
        private set
    var snapshots by mutableStateOf(emptyMap<String, ExtensionIndexSnapshot>())
        private set
    var loading by mutableStateOf<String?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    var filter by mutableIntStateOf(0)
    var runtime by mutableIntStateOf(0)

    private fun run(source: String, action: suspend () -> Unit) {
        if (loading != null) return
        loading = source
        failed = false
        scope.launch {
            try {
                action()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                failed = true
            } finally {
                loading = null
            }
        }
    }

    fun load() = run("") {
        sources = withContext(Dispatchers.IO) { repository.sources() }
        snapshots = withContext(Dispatchers.IO) {
            sources.mapNotNull { source -> repository.cached(source)?.let { source to it } }.toMap()
        }
    }

    private var requested = false

    fun loadDefault() {
        if (requested || loading != null || POCKETOSC_CATALOG !in sources || POCKETOSC_CATALOG in snapshots) return
        requested = true
        refresh(POCKETOSC_CATALOG)
    }

    fun refresh(source: String) = run(source) {
        if (source !in sources) {
            sources = withContext(Dispatchers.IO) {
                repository.addSource(source)
                repository.sources()
            }
            if (source == url.trim()) url = ""
        }
        val refreshed = repository.refresh(source)
        snapshots = snapshots + (source to refreshed)
    }

    fun remove(source: String) = run(source) {
        sources = withContext(Dispatchers.IO) {
            repository.removeSource(source)
            repository.sources()
        }
        snapshots = snapshots - source
    }

    fun matches(entry: ExtensionIndexEntry): Boolean {
        val caps = entry.manifest.capabilities
        return when (filter) {
            1 -> ExtensionCapability.SPEECH_RECOGNITION in caps
            2 -> ExtensionCapability.TRANSLATION in caps
            3 -> caps.size == 2
            else -> true
        } && (runtime == 0 || ExtensionRuntime.entries[runtime - 1] in entry.manifest.runtimes)
    }
}

@Composable
internal fun rememberExtensionCatalog(repository: ExtensionIndexRepository): ExtensionCatalogState {
    val scope = rememberCoroutineScope()
    val state = remember(repository) { ExtensionCatalogState(repository, scope) }
    LaunchedEffect(state) { state.load() }
    return state
}

internal fun LazyListScope.extensionCatalog(state: ExtensionCatalogState, tools: PocketSession, editable: Boolean) {
    val idle = state.loading == null
    if (state.failed || !idle) {
        item("catalog-status") {
            ExtensionNotes {
                if (state.failed) Note(stringResource(R.string.extensions_catalog_failure), error = true)
                if (!idle) Note(stringResource(R.string.extensions_catalog_loading))
            }
        }
    }
    if (state.loading == "") return
    if (state.snapshots.values.any { it.entries.isNotEmpty() }) {
        item("catalog-filters") { CatalogFilters(state) }
    }
    val records = tools.extensions.packages
    val catalogs = state.sources.map { source ->
        val entries = state.snapshots[source]?.entries.orEmpty().filter(state::matches).map { entry ->
            val offer = if (entry.channel == ExtensionIndexChannel.ARCHIVED) ExtensionOffer.ARCHIVED else
                entry.manifest.offer(records, BuildConfig.VERSION_NAME, source, entry.sha256)
            entry to offer
        }.sortedByDescending { it.second == ExtensionOffer.UPDATE }
        source to entries
    }.sortedByDescending { it.second.firstOrNull()?.second == ExtensionOffer.UPDATE }
    for ((source, entries) in catalogs) {
        val snapshot = state.snapshots[source]
        item(source) {
            Group {
                ActionRow(if (source == POCKETOSC_CATALOG) "PocketOSC" else source, icon = Glyph.Link, enabled = idle,
                    value = stringResource(if (state.loading == source) R.string.extensions_catalog_loading
                        else R.string.extensions_catalog_refresh), onClick = { state.refresh(source) })
                if (entries.isEmpty()) ExtensionNotes {
                    Note(stringResource(when {
                        snapshot == null -> R.string.extensions_catalog_not_loaded
                        snapshot.entries.isEmpty() -> R.string.extensions_catalog_empty
                        else -> R.string.extensions_no_matches
                    }))
                }
            }
        }
        items(entries, key = { source + "#" + it.first.manifest.id }) { (entry, offer) ->
            CatalogEntry(entry, source, offer, tools, editable && idle && tools.extensionSharing.hosting != entry.manifest.id)
        }
    }
    item("catalog-add") {
        var expand by rememberSaveable { mutableStateOf(false) }
        Group {
            ActionRow(stringResource(R.string.extensions_catalog_manage), icon = Glyph.Settings,
                onClick = { expand = !expand })
            if (!expand && state.sources.isNotEmpty()) return@Group
            for (source in state.sources) {
                ActionRow(stringResource(R.string.extensions_catalog_remove), subtitle = source, icon = Glyph.Close,
                    enabled = idle, onClick = { state.remove(source) })
            }
            if (POCKETOSC_CATALOG !in state.sources) {
                ActionRow(stringResource(R.string.extensions_catalog_default), icon = Glyph.Add, enabled = idle,
                    onClick = { state.refresh(POCKETOSC_CATALOG) })
            }
            OutlinedTextField(state.url, { state.url = it.take(2048) },
                Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 6.dp),
                label = { Text(stringResource(R.string.extensions_catalog_url)) }, singleLine = true)
            ActionRow(stringResource(R.string.extensions_catalog_add), icon = Glyph.Add,
                enabled = state.url.isNotBlank() && idle, onClick = { state.refresh(state.url.trim()) })
            ExtensionNotes { Note(stringResource(R.string.extensions_catalog_warning)) }
        }
    }
}

@Composable
private fun CatalogFilters(state: ExtensionCatalogState) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val capabilities = listOf(R.string.extensions_all, R.string.extensions_speech, R.string.extensions_translation,
        R.string.extensions_both)
    val runtimes = listOf(R.string.extensions_all, R.string.extensions_runtime_cloud,
        R.string.extensions_runtime_offline, R.string.extensions_lan)
    val active = listOf(capabilities[state.filter], runtimes[state.runtime])
        .filterNot { it == R.string.extensions_all }.ifEmpty { listOf(R.string.extensions_all) }
    Group {
        ActionRow(stringResource(R.string.extensions_filter), value = active.map { stringResource(it) }.joinToString(" · "),
            onClick = { expanded = !expanded })
        if (expanded) ExtensionNotes {
            FilterOptions(capabilities, state.filter) { state.filter = it }
            RowDivider()
            FilterOptions(runtimes, state.runtime) { state.runtime = it }
        }
    }
}

@Composable
private fun FilterOptions(labels: List<Int>, value: Int, update: (Int) -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        labels.forEachIndexed { index, label ->
            FilterChip(selected = value == index, onClick = { update(index) }, label = { Text(stringResource(label)) })
        }
    }
}

@Composable
internal fun modelLanguage(tag: String): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(tag, locale) { Locale.forLanguageTag(tag).getDisplayLanguage(locale).ifBlank { tag } }
}

@Composable
private fun CatalogEntry(entry: ExtensionIndexEntry, source: String, offer: ExtensionOffer, tools: PocketSession, editable: Boolean) {
    val manifest = entry.manifest
    val label = when (offer) {
        ExtensionOffer.INSTALL -> R.string.extensions_catalog_install
        ExtensionOffer.UPDATE -> R.string.extensions_catalog_update
        ExtensionOffer.CURRENT -> R.string.extensions_status_installed
        ExtensionOffer.CONFLICT -> R.string.extensions_catalog_conflict
        ExtensionOffer.INCOMPATIBLE -> R.string.extensions_catalog_incompatible
        ExtensionOffer.OLDER -> R.string.extensions_catalog_older
        ExtensionOffer.ARCHIVED -> R.string.extensions_catalog_archived
    }
    val channel = stringResource(when (entry.channel) {
        ExtensionIndexChannel.STABLE -> R.string.extensions_catalog_stable
        ExtensionIndexChannel.EXPERIMENTAL -> R.string.extensions_catalog_experimental
        ExtensionIndexChannel.ARCHIVED -> R.string.extensions_catalog_archived
    })
    var expanded by rememberSaveable(entry.sha256) { mutableStateOf(false) }
    Group {
        ActionRow(manifest.name, subtitle = extensionSummary(manifest) + " · " + channel,
            value = stringResource(R.string.extensions_details), icon = Glyph.Link, onClick = { expanded = !expanded })
        if (expanded) ExtensionNotes {
            ExtensionDetails(manifest, entry.sha256)
            Note(stringResource(R.string.extensions_verified, entry.verifiedAt, entry.verifiedDevices.joinToString()))
            Note(entry.downloadUrl)
        }
        val actionable = offer == ExtensionOffer.INSTALL || offer == ExtensionOffer.UPDATE
        val packs = if (offer == ExtensionOffer.INSTALL) manifest.modelPacks() else emptyList()
        var language by rememberSaveable(entry.sha256) { mutableStateOf(packs.firstOrNull()?.language) }
        val pack = packs.firstOrNull { it.language == language }
        if (pack != null) ExtensionNotes {
            if (packs.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (model in packs) FilterChip(selected = language == model.language,
                    onClick = { language = model.language }, enabled = editable, label = { Text(modelLanguage(model.language)) })
            }
            Note(stringResource(R.string.extensions_includes_model, modelLanguage(pack.language),
                Formatter.formatFileSize(LocalContext.current, pack.size)))
        }
        ActionRow(stringResource(label), icon = Glyph.Download,
            value = if (pack == null) Formatter.formatFileSize(LocalContext.current, entry.sizeBytes) else "",
            enabled = editable && actionable, notice = offer == ExtensionOffer.UPDATE,
            onClick = { tools.extensionPackages.install(entry, source, language) })
    }
}
