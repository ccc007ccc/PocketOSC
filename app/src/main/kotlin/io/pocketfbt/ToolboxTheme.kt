package io.pocketfbt

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// M3 uses container roles for dialogs, menus, chips and text fields independently of surface.
private val light = lightColorScheme(
    primary = Color(0xff006957), onPrimary = Color.White,
    primaryContainer = Color(0xffc9f3e7), onPrimaryContainer = Color(0xff004438),
    secondary = Color(0xff345f5b), onSecondary = Color.White,
    secondaryContainer = Color(0xffd7eee8), onSecondaryContainer = Color(0xff113f37),
    tertiary = Color(0xff365e91), onTertiary = Color.White,
    tertiaryContainer = Color(0xffd6e5ff), onTertiaryContainer = Color(0xff173f70),
    background = Color(0xffeff5f3), onBackground = Color(0xff112c2c),
    surface = Color.White, onSurface = Color(0xff112c2c), surfaceTint = Color(0xff006957),
    surfaceVariant = Color(0xffdcebe6), onSurfaceVariant = Color(0xff4b6561),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xfff3f8f6),
    surfaceContainer = Color(0xffe7f2ee), surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color(0xffdaeae5), surfaceBright = Color.White, surfaceDim = Color(0xffd4e5e0),
    outline = Color(0xff6d8882), outlineVariant = Color(0xffcfdfdb),
    inverseSurface = Color(0xff213636), inverseOnSurface = Color(0xffeff5f3), inversePrimary = Color(0xff6bf0ca),
    error = Color(0xffab3529), onError = Color.White,
    errorContainer = Color(0xffffe5de), onErrorContainer = Color(0xff6a1d12), scrim = Color(0xff031c1b)
)
private val dark = darkColorScheme(
    primary = Color(0xff6bf0ca), onPrimary = Color(0xff062e29),
    primaryContainer = Color(0xff16463f), onPrimaryContainer = Color(0xffa1ffe3),
    secondary = Color(0xffa4d6ca), onSecondary = Color(0xff143a32),
    secondaryContainer = Color(0xff234840), onSecondaryContainer = Color(0xffc3f4e6),
    tertiary = Color(0xffa7c8ff), onTertiary = Color(0xff072c56),
    tertiaryContainer = Color(0xff214674), onTertiaryContainer = Color(0xffd9e8ff),
    background = Color(0xff091315), onBackground = Color(0xffecf8f5),
    surface = Color(0xff132225), onSurface = Color(0xffecf8f5), surfaceTint = Color(0xff6bf0ca),
    surfaceVariant = Color(0xff23383a), onSurfaceVariant = Color(0xffabc5c1),
    surfaceContainerLowest = Color(0xff091315), surfaceContainerLow = Color(0xff0d1c1f),
    surfaceContainer = Color(0xff1a3031), surfaceContainerHigh = Color(0xff16292b),
    surfaceContainerHighest = Color(0xff263e3e), surfaceBright = Color(0xff334f50), surfaceDim = Color(0xff0d1b1d),
    outline = Color(0xff829c98), outlineVariant = Color(0xff345052),
    inverseSurface = Color(0xffdcebe6), inverseOnSurface = Color(0xff132225), inversePrimary = Color(0xff006957),
    error = Color(0xffffb39e), onError = Color(0xff571909),
    errorContainer = Color(0xff50291f), onErrorContainer = Color(0xffffd9cd), scrim = Color(0xff020e0e)
)

@Composable
internal fun ToolboxTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) dark else light, content = content)
}
