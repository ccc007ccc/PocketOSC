package io.pocketosc.ui.settings

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import io.pocketosc.R
import io.pocketosc.ui.Glyph
import io.pocketosc.ui.Note
import io.pocketosc.ui.PocketSheet
import io.pocketosc.ui.RoundButton
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val title = "QNN 2.53.0 · AI Stack License"

@Composable
internal fun QnnLicenseLink() {
    var open by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text(title) }
    if (open) PocketSheet(title, { open = false }) { LicenseReader() }
}

// APK assets may be compressed. PdfRenderer needs a seekable file starting at offset zero.
private fun Context.licenseDescriptor(): ParcelFileDescriptor {
    val file = File.createTempFile("qnn-license-", ".pdf", cacheDir)
    try {
        assets.open("licenses/QNN-LICENSE.pdf").use { input -> file.outputStream().use { input.copyTo(it) } }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    } finally {
        file.delete() // The open descriptor remains valid until the reader closes.
    }
}

private data class LicensePage(val index: Int, val count: Int, val image: ImageBitmap)

private fun PdfRenderer.readPage(index: Int) = openPage(index).use { page ->
    // Render one page at a fixed resolution. Zooming never allocates another bitmap.
    val scale = 1920f / maxOf(page.width, page.height)
    val bitmap = createBitmap((page.width * scale).roundToInt(), (page.height * scale).roundToInt())
    bitmap.eraseColor(android.graphics.Color.WHITE)
    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
    LicensePage(index, pageCount, bitmap.asImageBitmap())
}

@Composable
private fun LicenseReader() {
    val context = LocalContext.current
    var index by rememberSaveable { mutableIntStateOf(0) }
    var zoom by rememberSaveable { mutableIntStateOf(100) }
    var attempt by remember { mutableIntStateOf(0) }
    var failed by remember(attempt) { mutableStateOf(false) }
    var page by remember(attempt) { mutableStateOf<LicensePage?>(null) }
    LaunchedEffect(context, attempt) {
        try {
            withContext(Dispatchers.IO) {
                context.licenseDescriptor().use { descriptor ->
                    PdfRenderer(descriptor).use { renderer ->
                        snapshotFlow { index }.collect { page = renderer.readPage(it) }
                    }
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failed = true
        }
    }
    if (failed) {
        Note(stringResource(R.string.qnn_license_failed), error = true)
        TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.action_retry)) }
        return
    }

    val current = page
    val ready = current?.index == index
    var x by remember(index) { mutableStateOf(ScrollState(0)) }
    var y by remember(index) { mutableStateOf(ScrollState(0)) }
    fun changePage(delta: Int) {
        // Two taps can arrive before Compose disables the navigation buttons.
        val shown = page ?: return
        val next = index + delta
        if (shown.index == index && next in 0 until shown.count) index = next
    }
    fun changeZoom(next: Int) {
        if (next !in 100..400) return
        // Preserve the reading position, including when the page is panned sideways.
        val factor = next.toFloat() / zoom
        x = ScrollState((x.value * factor).roundToInt())
        y = ScrollState((y.value * factor).roundToInt())
        zoom = next
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RoundButton(Glyph.Back, stringResource(R.string.qnn_previous), enabled = ready && index > 0) { changePage(-1) }
            Text(if (current == null) "…" else "${index + 1} / ${current.count}", style = MaterialTheme.typography.labelLarge)
            RoundButton(Glyph.Chevron, stringResource(R.string.qnn_next),
                enabled = ready && index + 1 < current.count) { changePage(1) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            ZoomButton("−", stringResource(R.string.qnn_zoom_out), ready && zoom > 100) { changeZoom(zoom - 50) }
            Text("$zoom%", style = MaterialTheme.typography.labelLarge)
            ZoomButton("+", stringResource(R.string.qnn_zoom_in), ready && zoom < 400) { changeZoom(zoom + 50) }
        }
    }
    val height = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    BoxWithConstraints(Modifier.fillMaxWidth().height((height * .85f - 180.dp).coerceIn(120.dp, 650.dp))
        .clip(MaterialTheme.shapes.small), contentAlignment = Alignment.TopCenter) {
        if (current == null || !ready) CircularProgressIndicator(Modifier.align(Alignment.Center))
        else {
            val width = maxWidth * (zoom / 100f)
            Box(Modifier.verticalScroll(y).horizontalScroll(x)) {
                Image(current.image, "$title · ${index + 1} / ${current.count}",
                    Modifier.width(width).aspectRatio(current.image.width.toFloat() / current.image.height))
            }
        }
    }
}

@Composable
private fun ZoomButton(label: String, description: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick, Modifier.semantics { contentDescription = description }, enabled = enabled) {
        Text(label, style = MaterialTheme.typography.titleLarge)
    }
}
