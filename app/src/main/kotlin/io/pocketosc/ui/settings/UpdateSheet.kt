package io.pocketosc.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import io.pocketosc.BuildConfig
import io.pocketosc.MainActivity
import io.pocketosc.R
import io.pocketosc.i18n.LocalePreferences
import io.pocketosc.ui.*
import io.pocketosc.updates.Release
import io.pocketosc.updates.ReleaseCheck
import io.pocketosc.updates.ReleaseStatus
import kotlinx.coroutines.cancel

@Composable
internal fun UpdateSheet(activity: MainActivity, close: () -> Unit) {
    val open = rememberOpenLink()
    var attempt by remember { mutableIntStateOf(0) }
    var result by remember(attempt) { mutableStateOf<Release?>(null) }
    LaunchedEffect(activity, attempt) {
        val lifecycle = activity.lifecycle
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            close()
            return@LaunchedEffect
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                cancel()
                close()
            }
        }
        lifecycle.addObserver(observer)
        try {
            result = ReleaseCheck(language = LocalePreferences.language(activity)).check(BuildConfig.VERSION_NAME)
        } finally {
            lifecycle.removeObserver(observer)
        }
    }
    PocketSheet(stringResource(R.string.update_title), close) {
        val release = result
        val status = release?.status
        val error = when (status) {
            ReleaseStatus.LIMITED, ReleaseStatus.TIMEOUT, ReleaseStatus.NETWORK, ReleaseStatus.INVALID -> true
            else -> false
        }
        val title = when (status) {
            null -> R.string.update_loading
            ReleaseStatus.AVAILABLE -> R.string.update_available
            ReleaseStatus.CURRENT -> R.string.update_current
            ReleaseStatus.AHEAD -> R.string.update_ahead
            ReleaseStatus.UNPUBLISHED -> R.string.update_unpublished
            ReleaseStatus.LIMITED -> R.string.update_limited
            ReleaseStatus.TIMEOUT -> R.string.update_timeout
            ReleaseStatus.NETWORK -> R.string.update_network
            ReleaseStatus.INVALID -> R.string.update_invalid
        }
        val glyph = when (status) {
            ReleaseStatus.CURRENT -> Glyph.Check
            ReleaseStatus.AVAILABLE -> Glyph.Download
            null -> Glyph.Refresh
            else -> Glyph.Info
        }
        Panel {
            Row(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                GlyphTile(glyph, if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                Text(stringResource(title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
            if (release == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            VersionRow(stringResource(R.string.update_installed), BuildConfig.VERSION_NAME)
            if (release != null && release.version.isNotEmpty())
                VersionRow(stringResource(R.string.update_published), release.version)
            if (error) Note(stringResource(if (status == ReleaseStatus.LIMITED)
                R.string.update_later else R.string.update_try_again))
        }
        if (release != null && release.notes.isNotBlank()) Panel {
            Text(stringResource(R.string.update_summary), style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold)
            Text(release.notes, style = MaterialTheme.typography.bodyMedium)
        }
        if (release?.page != null) {
            PrimaryAction(stringResource(R.string.update_open), icon = Glyph.Link) { open(release.page) }
        } else if (error) {
            PrimaryAction(stringResource(R.string.action_retry), icon = Glyph.Refresh) { attempt++ }
        }
    }
}

@Composable
private fun VersionRow(label: String, version: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium)
        Text(version, Modifier.widthIn(max = 136.dp), fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.bodyMedium)
    }
}
