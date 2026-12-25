package ai.blizi.core.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Core palette. Phase 2 layers the reference photo on top of these surface colours. */
object BliziPalette {
    val Background = Color(0xFF04090D)
    val Surface = Color(0xFF0A1218)
    val SurfaceVariant = Color(0xFF101C24)
    val Outline = Color(0xFF2A4553)
    val OutlineVariant = Color(0xFF1A2E39)
    val OnBackground = Color(0xFFDCEBF2)
    val OnSurfaceVariant = Color(0xFF9DB4BF)
    val Cyan = Color(0xFF5FD8FF)
    val CyanDeep = Color(0xFF0E3A4D)
    val Success = Color(0xFF6DF0B8)
    val SuccessContainer = Color(0xFF0D3327)
    val Amber = Color(0xFFFFC857)
    val Danger = Color(0xFFFF6B6B)
}

private val BliziColorScheme = darkColorScheme(
    primary = BliziPalette.Cyan,
    onPrimary = Color(0xFF00212E),
    primaryContainer = BliziPalette.CyanDeep,
    onPrimaryContainer = Color(0xFFBDEBFF),
    secondary = Color(0xFF8CCBDF),
    onSecondary = Color(0xFF06202B),
    background = BliziPalette.Background,
    onBackground = BliziPalette.OnBackground,
    surface = BliziPalette.Surface,
    onSurface = BliziPalette.OnBackground,
    surfaceVariant = BliziPalette.SurfaceVariant,
    onSurfaceVariant = BliziPalette.OnSurfaceVariant,
    surfaceContainer = BliziPalette.Surface,
    surfaceContainerHigh = BliziPalette.SurfaceVariant,
    outline = BliziPalette.Outline,
    outlineVariant = BliziPalette.OutlineVariant,
    error = BliziPalette.Danger,
    onError = Color(0xFF2A0505),
    errorContainer = Color(0xFF4A1515),
    onErrorContainer = Color(0xFFFFDAD6),
)

@Composable
fun BliziTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = BliziColorScheme, content = content)
}
