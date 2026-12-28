package dev.hydra.soulofmuse.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val EmeraldAccent = Color(0xFF1E9E72)
private val EmeraldLight = Color(0xFF2EE6A6)
private val DeepNavy = Color(0xFF132238)
private val SlateSurface = Color(0xFF192B45)
private val SoftBgLight = Color(0xFFF4F6FA)
private val AlertRed = Color(0xFFD93025)
private val AlertRedDark = Color(0xFFFF6B63)
private val WarnAmber = Color(0xFFB45309)

private val LightColors = lightColorScheme(
    primary = EmeraldAccent,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD4F5E9),
    onPrimaryContainer = Color(0xFF063B28),
    secondary = DeepNavy,
    onSecondary = Color.White,
    background = SoftBgLight,
    onBackground = Color(0xFF101828),
    surface = Color.White,
    onSurface = Color(0xFF101828),
    surfaceVariant = Color(0xFFEAEFF7),
    onSurfaceVariant = Color(0xFF344054),
    error = AlertRed,
    onError = Color.White,
    tertiary = WarnAmber,
)

private val DarkColors = darkColorScheme(
    primary = EmeraldLight,
    onPrimary = Color(0xFF042619),
    primaryContainer = Color(0xFF0F4C36),
    onPrimaryContainer = Color(0xFFBDF7E2),
    secondary = Color(0xFF93C5FD),
    onSecondary = Color(0xFF0C1E35),
    background = Color(0xFF0B1422),
    onBackground = Color(0xFFF1F5F9),
    surface = DeepNavy,
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = SlateSurface,
    onSurfaceVariant = Color(0xFFCBD5E1),
    error = AlertRedDark,
    onError = Color(0xFF2B0907),
)

@Composable
fun SoulOfMuseTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}
