package az.inci.zdroid.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val colors = lightColorScheme(
    primary = Color(0xFF1F5FA8),
    secondary = Color(0xFF3C6E47),
    error = Color(0xFFB3261E),
)

@Composable
fun ZDroidTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, content = content)
}
