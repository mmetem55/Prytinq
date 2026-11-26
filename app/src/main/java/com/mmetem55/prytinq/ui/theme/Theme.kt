package com.mmetem55.prytinq.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

// Seed: HP printer-blue (#0073E6) expanded into a full Material 3 tonal palette by hand, for devices below Android 12 / without dynamic color.
private val HpBlue40 = Color(0xFF0061A4)
private val HpBlue80 = Color(0xFF9FCAFF)
private val HpBlue20 = Color(0xFF00497A)
private val HpBlue90 = Color(0xFFD1E4FF)
private val HpBlue10 = Color(0xFF001D36)

private val HpTeal40 = Color(0xFF4F6354)
private val HpTeal80 = Color(0xFFB5CCB9)
private val HpTeal20 = Color(0xFF384B3D)
private val HpTeal90 = Color(0xFFD1E8D4)

private val HpAmber40 = Color(0xFF6D5E0F)
private val HpAmber80 = Color(0xFFDBC66C)
private val HpAmber20 = Color(0xFF544600)
private val HpAmber90 = Color(0xFFF8E287)

private val Error40 = Color(0xFFBA1A1A)
private val Error80 = Color(0xFFFFB4AB)
private val Error20 = Color(0xFF690005)
private val Error90 = Color(0xFFFFDAD6)

private val LightColors = lightColorScheme(
    primary = HpBlue40,
    onPrimary = Color.White,
    primaryContainer = HpBlue90,
    onPrimaryContainer = HpBlue10,
    secondary = HpTeal40,
    onSecondary = Color.White,
    secondaryContainer = HpTeal90,
    onSecondaryContainer = HpTeal20,
    tertiary = HpAmber40,
    onTertiary = Color.White,
    tertiaryContainer = HpAmber90,
    onTertiaryContainer = HpAmber20,
    error = Error40,
    onError = Color.White,
    errorContainer = Error90,
    onErrorContainer = Error20,
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF1A1C1E),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1A1C1E),
    surfaceVariant = Color(0xFFDFE2EB),
    onSurfaceVariant = Color(0xFF43474E),
    outline = Color(0xFF73777F),
)

private val DarkColors = darkColorScheme(
    primary = HpBlue80,
    onPrimary = HpBlue20,
    primaryContainer = HpBlue20,
    onPrimaryContainer = HpBlue90,
    secondary = HpTeal80,
    onSecondary = HpTeal20,
    secondaryContainer = HpTeal20,
    onSecondaryContainer = HpTeal90,
    tertiary = HpAmber80,
    onTertiary = HpAmber20,
    tertiaryContainer = HpAmber20,
    onTertiaryContainer = HpAmber90,
    error = Error80,
    onError = Error20,
    errorContainer = Error20,
    onErrorContainer = Error90,
    background = Color(0xFF000000),
    onBackground = Color(0xFFE2E2E6),
    surface = Color(0xFF000000),
    onSurface = Color(0xFFE2E2E6),
    surfaceVariant = Color(0xFF43474E),
    onSurfaceVariant = Color(0xFFC3C7CF),
    outline = Color(0xFF8D9199),
)

/**
 * App theme: follows the system light/dark setting automatically ([isSystemInDarkTheme]) and, on Android 12+, the user's wallpaper-derived dynamic
 * color.
 */
@Composable
fun PrytinqTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)

        darkTheme -> DarkColors
        else -> LightColors
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !darkTheme
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = HpTypography,
        content = content,
    )
}
