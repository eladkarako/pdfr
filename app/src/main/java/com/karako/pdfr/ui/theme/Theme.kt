package com.karako.pdfr.ui.theme

import android.os.Build
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import com.karako.pdfr.R
import com.karako.pdfr.data.ThemeMode

/**
 * Dark palette with grey surfaces, so it is easier on the eyes than pure black
 * while still being clearly darker than the light theme.
 *
 * The values live in `colors.xml`; this function only names the Material slots
 * they fill.
 */
@Composable
private fun grayishDarkColors(): ColorScheme = darkColorScheme(
    primary = colorResource(R.color.theme_dark_primary),
    onPrimary = colorResource(R.color.theme_dark_on_primary),
    primaryContainer = colorResource(R.color.theme_dark_primary_container),
    onPrimaryContainer = colorResource(R.color.theme_dark_on_primary_container),
    secondary = colorResource(R.color.theme_dark_secondary),
    onSecondary = colorResource(R.color.theme_dark_on_secondary),
    secondaryContainer = colorResource(R.color.theme_dark_secondary_container),
    onSecondaryContainer = colorResource(R.color.theme_dark_on_secondary_container),
    tertiary = colorResource(R.color.theme_dark_tertiary),
    onTertiary = colorResource(R.color.theme_dark_on_tertiary),
    tertiaryContainer = colorResource(R.color.theme_dark_tertiary_container),
    onTertiaryContainer = colorResource(R.color.theme_dark_on_tertiary_container),
    background = colorResource(R.color.theme_dark_background),
    onBackground = colorResource(R.color.theme_dark_on_background),
    surface = colorResource(R.color.theme_dark_surface),
    onSurface = colorResource(R.color.theme_dark_on_surface),
    surfaceVariant = colorResource(R.color.theme_dark_surface_variant),
    onSurfaceVariant = colorResource(R.color.theme_dark_on_surface_variant),
    outline = colorResource(R.color.theme_dark_outline),
    outlineVariant = colorResource(R.color.theme_dark_outline_variant),
    // The default dark containers are tinted purple; keep the elevated
    // surfaces (menus, dialogs) in the same neutral grey as the rest.
    surfaceContainerLowest = colorResource(R.color.theme_dark_surface_container_lowest),
    surfaceContainerLow = colorResource(R.color.theme_dark_surface_container_low),
    surfaceContainer = colorResource(R.color.theme_dark_surface_container),
    surfaceContainerHigh = colorResource(R.color.theme_dark_surface_container_high),
    surfaceContainerHighest = colorResource(R.color.theme_dark_surface_container_highest),
)

/**
 * Pure-black palette for OLED panels. Surfaces stay black so unlit pixels use
 * no power, while outlines and secondary text keep enough contrast to read.
 */
@Composable
private fun amoledBlackColors(): ColorScheme = darkColorScheme(
    primary = colorResource(R.color.theme_amoled_primary),
    onPrimary = colorResource(R.color.theme_amoled_on_primary),
    primaryContainer = colorResource(R.color.theme_amoled_primary_container),
    onPrimaryContainer = colorResource(R.color.theme_amoled_on_primary_container),
    secondary = colorResource(R.color.theme_amoled_secondary),
    onSecondary = colorResource(R.color.theme_amoled_on_secondary),
    secondaryContainer = colorResource(R.color.theme_amoled_secondary_container),
    onSecondaryContainer = colorResource(R.color.theme_amoled_on_secondary_container),
    tertiary = colorResource(R.color.theme_amoled_tertiary),
    onTertiary = colorResource(R.color.theme_amoled_on_tertiary),
    tertiaryContainer = colorResource(R.color.theme_amoled_tertiary_container),
    onTertiaryContainer = colorResource(R.color.theme_amoled_on_tertiary_container),
    background = colorResource(R.color.theme_amoled_background),
    onBackground = colorResource(R.color.theme_amoled_on_background),
    surface = colorResource(R.color.theme_amoled_surface),
    onSurface = colorResource(R.color.theme_amoled_on_surface),
    surfaceVariant = colorResource(R.color.theme_amoled_surface_variant),
    onSurfaceVariant = colorResource(R.color.theme_amoled_on_surface_variant),
    outline = colorResource(R.color.theme_amoled_outline),
    outlineVariant = colorResource(R.color.theme_amoled_outline_variant),
    // Menus and dialogs stay near-black so the whole theme reads as AMOLED
    // black; the slight lift keeps their edges visible against the black
    // background.
    surfaceContainerLowest = colorResource(R.color.theme_amoled_surface_container_lowest),
    surfaceContainerLow = colorResource(R.color.theme_amoled_surface_container_low),
    surfaceContainer = colorResource(R.color.theme_amoled_surface_container),
    surfaceContainerHigh = colorResource(R.color.theme_amoled_surface_container_high),
    surfaceContainerHighest = colorResource(R.color.theme_amoled_surface_container_highest),
)

/** True when [this] mode should use a dark status bar and dark palette. */
fun ThemeMode.isDark(systemDark: Boolean): Boolean = when (this) {
    ThemeMode.SYSTEM -> systemDark
    ThemeMode.LIGHT -> false
    ThemeMode.DARK, ThemeMode.AMOLED -> true
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PDFrTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val systemDark = isSystemInDarkTheme()
    val darkTheme = themeMode.isDark(systemDark)

    val colorScheme = when (themeMode) {
        ThemeMode.SYSTEM ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (systemDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            } else if (systemDark) {
                grayishDarkColors()
            } else {
                lightColorScheme()
            }

        ThemeMode.LIGHT -> lightColorScheme()
        ThemeMode.DARK -> grayishDarkColors()
        ThemeMode.AMOLED -> amoledBlackColors()
    }

    MaterialTheme(colorScheme = colorScheme) {
        // Material3 components pick up the primary-coloured ripple, while the
        // foundation local covers selectable rows and other non-Material
        // clickables. Both make a press easy to see on a dim TV screen.
        CompositionLocalProvider(
            LocalRippleConfiguration provides RippleConfiguration(color = colorScheme.primary),
            LocalIndication provides ripple(color = colorScheme.primary),
        ) {
            content()
        }
    }
}
