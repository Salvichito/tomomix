package com.fluorescente.tomomix.ui

import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.LocalActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import com.fluorescente.tomomix.R
import com.fluorescente.tomomix.data.Settings

/** Nunito: the closest open match to the iOS app's rounded system font. */
private fun nunito(weight: Int) = Font(
    R.font.nunito, FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

val Rounded = FontFamily(
    nunito(400), nunito(500), nunito(600), nunito(700), nunito(800), nunito(900),
)

/** The iOS `.tomo` style: rounded, heavy. */
fun tomoStyle(size: Float) = TextStyle(fontFamily = Rounded, fontWeight = FontWeight.ExtraBold, fontSize = androidx.compose.ui.unit.TextUnit(size, androidx.compose.ui.unit.TextUnitType.Sp))

private val LightColors = lightColorScheme(
    primary = Color(0xFF6B4FD8),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE6DEFF),
    onPrimaryContainer = Color(0xFF22005D),
    secondary = Color(0xFF8B5D9C),
    secondaryContainer = Color(0xFFF7DAFF),
    tertiary = Color(0xFFB4567A),
    tertiaryContainer = Color(0xFFFFD9E3),
    background = Color(0xFFF6F1FF),
    surface = Color(0xFFFDF8FF),
    surfaceContainer = Color(0xFFF1EBFA),
    surfaceContainerHigh = Color(0xFFEBE5F4),
    surfaceContainerHighest = Color(0xFFE6E0EE),
    surfaceContainerLow = Color(0xFFF7F1FF),
    error = Color(0xFFBA1A1A),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFCABEFF),
    onPrimary = Color(0xFF34148F),
    primaryContainer = Color(0xFF4C33BE),
    onPrimaryContainer = Color(0xFFE6DEFF),
    secondary = Color(0xFFE9B6FA),
    secondaryContainer = Color(0xFF6A3F7B),
    tertiary = Color(0xFFFFB0CA),
    tertiaryContainer = Color(0xFF8F3F61),
    background = Color(0xFF15121C),
    surface = Color(0xFF15121C),
    surfaceContainer = Color(0xFF221E2A),
    surfaceContainerHigh = Color(0xFF2C2835),
    surfaceContainerHighest = Color(0xFF373340),
    surfaceContainerLow = Color(0xFF1D1A24),
)

private val baseType = Typography()
private val AppTypography = Typography(
    displayLarge = baseType.displayLarge.copy(fontFamily = Rounded, fontWeight = FontWeight.Black),
    displayMedium = baseType.displayMedium.copy(fontFamily = Rounded, fontWeight = FontWeight.Black),
    displaySmall = baseType.displaySmall.copy(fontFamily = Rounded, fontWeight = FontWeight.ExtraBold),
    headlineLarge = baseType.headlineLarge.copy(fontFamily = Rounded, fontWeight = FontWeight.ExtraBold),
    headlineMedium = baseType.headlineMedium.copy(fontFamily = Rounded, fontWeight = FontWeight.ExtraBold),
    headlineSmall = baseType.headlineSmall.copy(fontFamily = Rounded, fontWeight = FontWeight.ExtraBold),
    titleLarge = baseType.titleLarge.copy(fontFamily = Rounded, fontWeight = FontWeight.ExtraBold),
    titleMedium = baseType.titleMedium.copy(fontFamily = Rounded, fontWeight = FontWeight.Bold),
    titleSmall = baseType.titleSmall.copy(fontFamily = Rounded, fontWeight = FontWeight.Bold),
    bodyLarge = baseType.bodyLarge.copy(fontFamily = Rounded, fontWeight = FontWeight.Medium),
    bodyMedium = baseType.bodyMedium.copy(fontFamily = Rounded, fontWeight = FontWeight.Medium),
    bodySmall = baseType.bodySmall.copy(fontFamily = Rounded, fontWeight = FontWeight.Medium),
    labelLarge = baseType.labelLarge.copy(fontFamily = Rounded, fontWeight = FontWeight.Bold),
    labelMedium = baseType.labelMedium.copy(fontFamily = Rounded, fontWeight = FontWeight.Bold),
    labelSmall = baseType.labelSmall.copy(fontFamily = Rounded, fontWeight = FontWeight.Bold),
)

@Composable
fun isAppDark(): Boolean {
    val tick by Settings.changes.collectAsState()
    @Suppress("UNUSED_EXPRESSION") tick
    return when (Settings.appearance) {
        "light" -> false
        "dark" -> true
        else -> isSystemInDarkTheme()
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TomomixTheme(content: @Composable () -> Unit) {
    val dark = isAppDark()
    val colors = if (dark) DarkColors else LightColors
    // System bars follow the in-app Appearance, not the phone's: fully
    // transparent bars (no white 3-button scrim) with light or dark icons,
    // and a window background that matches, so nothing light shows through.
    // Android only: iOS's home indicator adapts by itself.
    val activity = LocalActivity.current as? ComponentActivity
    val windowBg = colors.background.toArgb()
    SideEffect {
        activity ?: return@SideEffect
        val style = if (dark) SystemBarStyle.dark(AndroidColor.TRANSPARENT)
            else SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        activity.enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        activity.window.isNavigationBarContrastEnforced = false
        activity.window.setBackgroundDrawable(ColorDrawable(windowBg))
    }
    MaterialExpressiveTheme(
        colorScheme = colors,
        motionScheme = MotionScheme.expressive(),
        typography = AppTypography,
        content = content,
    )
}
