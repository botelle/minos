package org.botelle.minos.ui.theme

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

// Fallback palette (pre-Android 12, no dynamic color): deep navy like the
// launcher background, with a warm accent for CI/status highlights.
private val DarkColors = darkColorScheme(
    primary = Color(0xFF8FB6E8),
    secondary = Color(0xFFD9B36A),
    surface = Color(0xFF141C26),
    background = Color(0xFF10161E),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF1C2A3A),
    secondary = Color(0xFF8A6A2F),
)

@Composable
fun MinosTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> DarkColors
        else -> LightColors
    }
    MaterialTheme(colorScheme = colors, content = content)
}
