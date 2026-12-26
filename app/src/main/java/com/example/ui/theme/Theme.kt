package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

enum class AppThemeMode {
    SYSTEM,
    LIGHT,
    DARK
}

// ChatMe is light-theme only (Cream Honey); the "dark" scheme intentionally
// resolves to the same warm light palette so system dark mode stays creamy.
private val DarkColorScheme = lightColorScheme(
    primary = HoneyPrimary,
    onPrimary = WarmText,
    primaryContainer = HoneyContainer,
    onPrimaryContainer = HoneyOnContainer,
    secondary = TealAccent,
    onSecondary = Color.White,
    secondaryContainer = TealContainer,
    onSecondaryContainer = TealAccent,
    background = CreamBackground,
    onBackground = WarmText,
    surface = CreamSurface,
    onSurface = WarmText,
    surfaceVariant = CreamSurfaceVariant,
    onSurfaceVariant = WarmTextVariant,
    outline = CreamBorder,
    outlineVariant = CreamBorder
)

private val LightColorScheme = lightColorScheme(
    primary = HoneyPrimary,
    onPrimary = WarmText,
    primaryContainer = HoneyContainer,
    onPrimaryContainer = HoneyOnContainer,
    secondary = TealAccent,
    onSecondary = Color.White,
    secondaryContainer = TealContainer,
    onSecondaryContainer = TealAccent,
    background = CreamBackground,
    onBackground = WarmText,
    surface = CreamSurface,
    onSurface = WarmText,
    surfaceVariant = CreamSurfaceVariant,
    onSurfaceVariant = WarmTextVariant,
    outline = CreamBorder,
    outlineVariant = CreamBorder
)

@Composable
fun LinkUpMessengerTheme(
    themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
        AppThemeMode.LIGHT -> false
        AppThemeMode.DARK -> true
    }

    // Cream Honey always wins over dynamic/system colours.
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}

@Composable
fun ChatMeTheme(
    themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    LinkUpMessengerTheme(themeMode = themeMode, dynamicColor = dynamicColor, content = content)
}
