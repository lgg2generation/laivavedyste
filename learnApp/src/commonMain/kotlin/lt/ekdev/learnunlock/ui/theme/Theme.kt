package lt.ekdev.learnunlock.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// A calm forest green with a warm amber accent.
private val Forest = Color(0xFF2E5E4E)
private val ForestLight = Color(0xFFCDE8DC)
private val Amber = Color(0xFFD9922E)

private val LightColors = lightColorScheme(
    primary = Forest,
    onPrimary = Color.White,
    primaryContainer = ForestLight,
    onPrimaryContainer = Color(0xFF0B2A20),
    secondary = Color(0xFF4D6359),
    tertiary = Amber,
    onTertiary = Color.White,
    background = Color(0xFFF6F8F7),
    onBackground = Color(0xFF151B19),
    surface = Color.White,
    onSurface = Color(0xFF151B19),
    surfaceVariant = Color(0xFFE3EAE6),
    onSurfaceVariant = Color(0xFF414B46),
    outline = Color(0xFFA3B0AA),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8ED3B6),
    onPrimary = Color(0xFF003827),
    primaryContainer = Color(0xFF1F4A3C),
    onPrimaryContainer = ForestLight,
    secondary = Color(0xFFB3CCC0),
    tertiary = Color(0xFFF2B866),
    onTertiary = Color(0xFF3F2600),
    background = Color(0xFF0F1513),
    onBackground = Color(0xFFDEE4E1),
    surface = Color(0xFF171E1B),
    onSurface = Color(0xFFDEE4E1),
    surfaceVariant = Color(0xFF29322E),
    onSurfaceVariant = Color(0xFFBDC9C3),
    outline = Color(0xFF5B6762),
)

/** Material 3 theme; follows the system light/dark setting. */
@Composable
fun LearnTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}
