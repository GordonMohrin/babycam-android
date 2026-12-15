package de.mohrin.babyphone.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Night = Color(0xFF2B3A67)
private val Moon = Color(0xFFFFE7A3)

val StatusGood = Color(0xFF2E7D32)
val StatusWarn = Color(0xFFF9A825)
val StatusBad = Color(0xFFC62828)

@Composable
fun BabyphoneTheme(content: @Composable () -> Unit) {
    val colors = if (isSystemInDarkTheme()) {
        darkColorScheme(primary = Moon, onPrimary = Night, secondary = Moon)
    } else {
        lightColorScheme(primary = Night, onPrimary = Color.White, secondary = Night)
    }
    MaterialTheme(colorScheme = colors, content = content)
}
