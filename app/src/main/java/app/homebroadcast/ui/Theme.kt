package app.homebroadcast.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val BrightBlue = Color(0xFF8AB4F8)
val RecOrange = Color(0xFFFF8A65)
val OkGreen = Color(0xFF81C995)
val ErrRed = Color(0xFFFF6B6B)
val DimText = Color(0xFFA9B2BF)
val OnBrightBlue = Color(0xFF0B1D3A)
val OnRecOrange = Color(0xFF3A1200)

private val Colors = darkColorScheme(
    primary = BrightBlue,
    onPrimary = OnBrightBlue,
    primaryContainer = Color(0xFF1F3A5F),
    onPrimaryContainer = Color(0xFFD7E6FF),
    secondary = Color(0xFF9CC7FF),
    onSecondary = Color(0xFF06203F),
    secondaryContainer = Color(0xFF25364B),
    onSecondaryContainer = Color(0xFFD7E6FF),
    tertiary = RecOrange,
    onTertiary = OnRecOrange,
    background = Color(0xFF0E1116),
    onBackground = Color(0xFFE6EAF0),
    surface = Color(0xFF141920),
    onSurface = Color(0xFFE6EAF0),
    surfaceVariant = Color(0xFF1C232D),
    onSurfaceVariant = DimText,
    outline = Color(0xFF3A4350),
    outlineVariant = Color(0xFF2A323D),
    error = ErrRed,
)

@Composable
fun HomeBroadcastTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, content = content)
}
