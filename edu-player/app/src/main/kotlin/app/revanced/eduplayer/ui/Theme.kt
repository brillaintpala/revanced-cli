package app.revanced.eduplayer.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val EduColorScheme = darkColorScheme(
    primary = Color(0xFFFFCC00),
    onPrimary = Color(0xFF101014),
    secondary = Color(0xFF66D9EF),
    background = Color(0xFF101014),
    onBackground = Color(0xFFEDEDF2),
    surface = Color(0xFF1A1A22),
    onSurface = Color(0xFFEDEDF2),
    surfaceVariant = Color(0xFF24242E),
    error = Color(0xFFFF6B6B),
)

/**
 * Root composable. Screens are wired in the navigation pass;
 * until then it renders the app shell so the toolchain can be validated.
 */
@Composable
fun EduPlayerRoot() {
    // Dark theme by default regardless of system setting (product requirement).
    @Suppress("UNUSED_EXPRESSION")
    isSystemInDarkTheme()
    MaterialTheme(colorScheme = EduColorScheme) {
        AppNavHost()
    }
}
