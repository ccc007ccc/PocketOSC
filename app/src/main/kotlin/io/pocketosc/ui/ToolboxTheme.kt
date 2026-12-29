package io.pocketosc.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import io.pocketosc.DeviceProfile
import io.pocketosc.MainActivity
import io.pocketosc.i18n.LocalePreferences
import io.pocketosc.i18n.statusText

// Keep the platform's font scale, including nonlinear large-text scaling.
// Explicit role sizes keep the solid and glass paths in sync.
internal fun pocketTypography(base: Typography): Typography = base.run {
    copy(
        displayLarge = displayLarge.copy(fontSize = 30.sp, lineHeight = 37.sp),
        displayMedium = displayMedium.copy(fontSize = 25.sp, lineHeight = 32.sp),
        displaySmall = displaySmall.copy(fontSize = 20.sp, lineHeight = 26.sp),
        headlineLarge = headlineLarge.copy(fontSize = 28.sp, lineHeight = 35.sp),
        headlineMedium = headlineMedium.copy(fontSize = 24.sp, lineHeight = 30.sp),
        headlineSmall = headlineSmall.copy(fontSize = 19.sp, lineHeight = 25.sp),
        titleLarge = titleLarge.copy(fontSize = 18.sp, lineHeight = 24.sp),
        titleMedium = titleMedium.copy(fontSize = 15.sp, lineHeight = 20.sp),
        titleSmall = titleSmall.copy(fontSize = 14.sp, lineHeight = 19.sp),
        bodyLarge = bodyLarge.copy(fontSize = 15.sp, lineHeight = 21.sp),
        bodyMedium = bodyMedium.copy(fontSize = 13.5.sp, lineHeight = 18.sp),
        bodySmall = bodySmall.copy(fontSize = 12.sp, lineHeight = 17.sp),
        labelLarge = labelLarge.copy(fontSize = 14.sp, lineHeight = 18.sp),
        labelMedium = labelMedium.copy(fontSize = 12.sp, lineHeight = 16.sp),
        labelSmall = labelSmall.copy(fontSize = 11.sp, lineHeight = 15.sp),
    )
}

private val light = lightColorScheme(
    primary = Color(0xff007963), onPrimary = Color.White,
    primaryContainer = Color(0xffd3f5e9), onPrimaryContainer = Color(0xff004f41),
    secondary = Color(0xff486660), secondaryContainer = Color(0xffe4f3ed), onSecondaryContainer = Color(0xff135747),
    tertiary = Color(0xff2e68b4), tertiaryContainer = Color(0xffdceafe), onTertiaryContainer = Color(0xff1b4982),
    background = Color(0xfff3f4f8), onBackground = Color(0xff172028),
    surface = Color.White, onSurface = Color(0xff172028), surfaceTint = Color.Transparent,
    surfaceVariant = Color(0xffe9ebf0), onSurfaceVariant = Color(0xff606974),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xfff6f7fa),
    surfaceContainer = Color(0xffedeef3), surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color(0xffe3e6eb), surfaceBright = Color.White, surfaceDim = Color(0xffdce1e7),
    outline = Color(0xff808b99), outlineVariant = Color(0xffdfe3e9),
    inverseSurface = Color(0xff172028), inverseOnSurface = Color.White, inversePrimary = Color(0xff68e8c2),
    error = Color(0xffc03738), onError = Color.White, errorContainer = Color(0xffffe9e7),
    onErrorContainer = Color(0xff8b2527), scrim = Color(0xff14181e)
)
private val dark = darkColorScheme(
    primary = Color(0xff66e6bb), onPrimary = Color(0xff003a2f),
    primaryContainer = Color(0xff143e34), onPrimaryContainer = Color(0xffa5f6d9),
    secondary = Color(0xffa0cfc0), secondaryContainer = Color(0xff1e3c36), onSecondaryContainer = Color(0xffc4f0df),
    tertiary = Color(0xffa7caff), tertiaryContainer = Color(0xff193759), onTertiaryContainer = Color(0xffd5e8ff),
    background = Color(0xff0b0d10), onBackground = Color(0xfff3f6fa),
    surface = Color(0xff1b1e23), onSurface = Color(0xfff3f6fa), surfaceTint = Color.Transparent,
    surfaceVariant = Color(0xff2e3239), onSurfaceVariant = Color(0xffb2bac5),
    surfaceContainerLowest = Color(0xff0b0d10), surfaceContainerLow = Color(0xff15181c),
    surfaceContainer = Color(0xff25292f), surfaceContainerHigh = Color(0xff22252b),
    surfaceContainerHighest = Color(0xff343941), surfaceBright = Color(0xff393e46), surfaceDim = Color(0xff111418),
    outline = Color(0xff88919e), outlineVariant = Color(0xff363b43),
    inverseSurface = Color.White, inverseOnSurface = Color(0xff172028), inversePrimary = Color(0xff007963),
    error = Color(0xffff938d), onError = Color(0xff5e1418),
    errorContainer = Color(0xff4c2227), onErrorContainer = Color(0xffffdfda), scrim = Color.Black
)

internal val LocalDevice = staticCompositionLocalOf { DeviceProfile.STANDARD }
internal val LocalLanguage = staticCompositionLocalOf { "zh" }
internal val LocalNight = staticCompositionLocalOf { false }
internal val LocalGlass = staticCompositionLocalOf { false }
internal val LocalReduced = staticCompositionLocalOf { false }

@Composable internal fun notice(value: String) = statusText(value, LocalLanguage.current)

@Composable
internal fun ToolboxTheme(activity: MainActivity, content: @Composable () -> Unit) {
    val session = activity.tools
    val night = when (session.appearance) {
        "light" -> false
        "dark" -> true
        else -> isSystemInDarkTheme()
    }
    val colors = if (night) dark else light
    val context = LocalContext.current
    val language = remember(context, LocalConfiguration.current) { LocalePreferences.language(context) }
    val glass = Build.VERSION.SDK_INT >= 31 && LocalDevice.current.supportsGlass
    val reduced = !glass || session.reduceGlass || session.ui.cameraOpen
    SideEffect {
        WindowCompat.getInsetsController(activity.window, activity.window.decorView).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }
    }
    CompositionLocalProvider(LocalLanguage provides language, LocalNight provides night,
        LocalGlass provides glass, LocalReduced provides reduced) {
        if (Build.VERSION.SDK_INT >= 31 && glass) GlassKit.Theme(colors, night, reduced, content)
        else MaterialTheme(colorScheme = colors, typography = remember { pocketTypography(Typography()) }, content = content)
    }
}
