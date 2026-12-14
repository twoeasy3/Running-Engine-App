package dev.runningengine.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val RaceOrange = Color(0xFFFF6A00)
val RedlineRed = Color(0xFFE53935)
val NitroBlue = Color(0xFF29B6F6)
val NitroPurple = Color(0xFFB388FF)
val GaugeGrey = Color(0xFF3A3A3A)

private val scheme = darkColorScheme(
    primary = RaceOrange,
    onPrimary = Color.Black,
    secondary = NitroBlue,
    onSecondary = Color.Black,
    tertiary = NitroPurple,
    background = Color(0xFF0E0E0E),
    surface = Color(0xFF161616),
    surfaceVariant = Color(0xFF222222),
    onBackground = Color(0xFFEDEDED),
    onSurface = Color(0xFFEDEDED),
)

@Composable
fun RunningEngineTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, content = content)
}
