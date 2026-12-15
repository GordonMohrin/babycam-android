package de.mohrin.babyphone.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * "Nachtlicht": deep night indigo with a warm moon gold (see docs/DESIGN.md). Dark is the
 * design's home (the phone lies next to the bed at night); the light scheme is the day version.
 * The meaning of the status colours below is fixed in docs/UX.md section 2.
 */
private val Night = Color(0xFF0E1530)
private val NightCard = Color(0xFF18214A)
private val NightIndigo = Color(0xFF2B3A67)
private val Moon = Color(0xFFFFE7A3)

private val Day = Color(0xFFFBF8F1)
private val DayCard = Color(0xFFF2EDDF)
private val DayInk = Color(0xFF1B2347)

val StatusGood = Color(0xFF2E7D32)
val StatusWarn = Color(0xFFF9A825)
val StatusBad = Color(0xFFC62828)

private val BabyphoneShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

private val DarkColors = darkColorScheme(
    primary = Moon,
    onPrimary = Night,
    primaryContainer = NightIndigo,
    onPrimaryContainer = Moon,
    secondary = Moon,
    onSecondary = Night,
    secondaryContainer = NightIndigo,
    onSecondaryContainer = Moon,
    background = Night,
    onBackground = Color(0xFFF3F0E6),
    surface = Night,
    onSurface = Color(0xFFF3F0E6),
    surfaceVariant = NightCard,
    onSurfaceVariant = Color(0xFFC5CBE6),
    surfaceContainerLowest = Color(0xFF0A1028),
    surfaceContainerLow = Color(0xFF131B3D),
    surfaceContainer = NightCard,
    surfaceContainerHigh = NightCard,
    surfaceContainerHighest = NightCard,
    outline = Color(0xFF6F7BB0),
    outlineVariant = Color(0xFF2E3A6E),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF1A0000),
)

private val LightColors = lightColorScheme(
    primary = NightIndigo,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE3E7FA),
    onPrimaryContainer = DayInk,
    secondary = NightIndigo,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE3E7FA),
    onSecondaryContainer = DayInk,
    background = Day,
    onBackground = DayInk,
    surface = Day,
    onSurface = DayInk,
    surfaceVariant = DayCard,
    onSurfaceVariant = Color(0xFF434C78),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF7F3E8),
    surfaceContainer = DayCard,
    surfaceContainerHigh = DayCard,
    surfaceContainerHighest = DayCard,
    outline = Color(0xFF5A6490),
    outlineVariant = Color(0xFFD9D3C2),
)

@Composable
fun BabyphoneTheme(content: @Composable () -> Unit) {
    val colors = if (isSystemInDarkTheme()) DarkColors else LightColors
    MaterialTheme(colorScheme = colors, shapes = BabyphoneShapes, content = content)
}
