package io.pocketosc.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.pocketosc.Page

/** Small, local set of matching 24-unit strokes. No downloadable icon font. */
internal val Page.glyph: Glyph get() = when (this) {
    Page.TEXT -> Glyph.Chat
    Page.CAPTIONS -> Glyph.Voice
    Page.QUEST -> Glyph.Monitor
    Page.TRACKING -> Glyph.Body
    Page.SETTINGS -> Glyph.Settings
}

internal enum class Glyph(private val line: String, private val fill: String = "") {
    Chat("M9 18.5L4.3 21L5.4 16.4C3.6 15 2.5 13 2.5 10.6C2.5 6 6.7 2.8 12 2.8C17.3 2.8 21.5 6 21.5 10.6C21.5 15.2 17.3 18.5 12 18.5Z M8 9H16 M8 13H13"),
    Voice("M3 10V14 M7.5 6.5V17.5 M12 3V21 M16.5 7V17 M21 10V14"),
    Monitor("M3 5H21Q22 5 22 6V17Q22 18 21 18H3Q2 18 2 17V6Q2 5 3 5Z M6 12H9L11 8L14 15L16 12H18 M8 21H16 M12 18V21"),
    Heart("M12 21L4 13C-2 6 6 -1 12 6C18 -1 26 6 20 13Z"),
    Body("M3 8L12 10L21 8 M12 10V14 M7 21L12 14L17 21 M14.3 4.5A2.3 2.3 0 1 1 9.7 4.5A2.3 2.3 0 1 1 14.3 4.5"),
    Settings("M10 2.5H14L14.7 5L17 6.3L19.5 5.8L21.5 9.2L19.7 11V13L21.5 14.8L19.5 18.2L17 17.7L14.7 19L14 21.5H10L9.3 19L7 17.7L4.5 18.2L2.5 14.8L4.3 13V11L2.5 9.2L4.5 5.8L7 6.3L9.3 5Z M15.5 12A3.5 3.5 0 1 1 8.5 12A3.5 3.5 0 1 1 15.5 12"),
    Target("M20 12A8 8 0 1 1 4 12A8 8 0 1 1 20 12 M12 2V6 M12 18V22 M2 12H6 M18 12H22 M14 12A2 2 0 1 1 10 12A2 2 0 1 1 14 12"),
    Web("M21.5 12A9.5 9.5 0 1 1 2.5 12A9.5 9.5 0 1 1 21.5 12 M2.5 12H21.5 M12 2.5C6.6 7.2 6.6 16.8 12 21.5C17.4 16.8 17.4 7.2 12 2.5"),
    Models("M12 2L22 7.4L12 12.7L2 7.4Z M2 12L12 17.4L22 12 M2 16.7L12 22L22 16.7"),
    Download("M12 3V15 M7 10L12 15L17 10 M3 15V18Q3 21 6 21H18Q21 21 21 18V15"),
    Send("M12 20V4 M5 11L12 4L19 11"),
    Chevron("M9 5.5L15.5 12L9 18.5"),
    Down("M5.5 9L12 15.5L18.5 9"),
    Back("M15 5.5L8.5 12L15 18.5"),
    Check("M4 12L9.5 17.5L20 6.5"),
    Add("M12 4V20M4 12H20"),
    Close("M5.5 5.5L18.5 18.5 M5.5 18.5L18.5 5.5"),
    More("", "M6.5 12A1.8 1.8 0 1 1 2.9 12A1.8 1.8 0 1 1 6.5 12 M13.8 12A1.8 1.8 0 1 1 10.2 12A1.8 1.8 0 1 1 13.8 12 M21.1 12A1.8 1.8 0 1 1 17.5 12A1.8 1.8 0 1 1 21.1 12"),
    Mic("M9 5A3 3 0 1 1 15 5V11A3 3 0 0 1 9 11Z M5 10V11A7 7 0 0 0 19 11V10 M12 18V22"),
    Keyboard("M5 5H19Q22 5 22 8V16Q22 19 19 19H5Q2 19 2 16V8Q2 5 5 5Z M6 9H6.1M10 9H10.1M14 9H14.1M18 9H18.1M6 12H6.1M10 12H10.1M14 12H14.1M18 12H18.1M8 15H16"),
    Copy("M10 8H19Q21 8 21 10V19Q21 21 19 21H10Q8 21 8 19V10Q8 8 10 8Z M4 16Q3 16 3 14V5Q3 3 5 3H14Q16 3 16 4"),
    Bolt("M14 2L4 14H11L10 22L20 9H13Z"),
    Radio("M7 7Q2 12 7 17 M17 7Q22 12 17 17 M4 4Q-3 12 4 20 M20 4Q27 12 20 20 M14.5 12A2.5 2.5 0 1 1 9.5 12A2.5 2.5 0 1 1 14.5 12"),
    Sound("M3 9H7L12 5V19L7 15H3Z M16 9Q19 12 16 15 M18.5 5.5Q25 12 18.5 18.5"),
    Clock("M21.5 12A9.5 9.5 0 1 1 2.5 12A9.5 9.5 0 1 1 21.5 12 M12 7V12L15 14"),
    Translate("M2 6H14M8 3V6M12 6Q10 14 3 17 M5 9Q7 13 11 15 M12 21L17 9L22 21 M14 17H20"),
    Screen("M5 3H19Q22 3 22 6V15Q22 18 19 18H5Q2 18 2 15V6Q2 3 5 3 Z M12 18V21M8 21H16 M6 7L9 7"),
    Camera("M8 6L9.5 3.5H14.5L16 6H19Q22 6 22 9V17Q22 20 19 20H5Q2 20 2 17V9Q2 6 5 6Z M16 13A4 4 0 1 1 8 13A4 4 0 1 1 16 13"),
    Phrases("M6 3H18V21L12 17L6 21Z"),
    Link("M10 14L14 10 M9 7L12 4A5.6 5.6 0 0 1 20 12L17 15 M15 17L12 20A5.6 5.6 0 0 1 4 12L7 9"),
    Info("M21.5 12A9.5 9.5 0 1 1 2.5 12A9.5 9.5 0 1 1 21.5 12 M12 11V17 M12 7V7.1"),
    Stop("", "M7 5H17Q19 5 19 7V17Q19 19 17 19H7Q5 19 5 17V7Q5 5 7 5"),
    Refresh("M20 5V10H15M20 10A8.6 8.6 0 1 0 20 15"),
    Chart("M4 19V12M10 19V5M16 19V9M22 19H2"),
    Tune("M3 7H6 M10 7H21 M3 17H14 M18 17H21 M10 7A2 2 0 1 1 6 7A2 2 0 1 1 10 7 M18 17A2 2 0 1 1 14 17A2 2 0 1 1 18 17");

    val vector by lazy {
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            if (line.isNotBlank()) addPath(PathParser().parsePathString(line).toNodes(),
                stroke = SolidColor(Color.Black), strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
            if (fill.isNotBlank()) addPath(PathParser().parsePathString(fill).toNodes(), fill = SolidColor(Color.Black))
        }.build()
    }
}

@Composable
internal fun Symbol(glyph: Glyph, modifier: Modifier = Modifier, description: String? = null, size: Dp = 22.dp,
                    tint: Color = LocalContentColor.current) {
    Icon(glyph.vector, description, modifier.size(size), tint = tint)
}
