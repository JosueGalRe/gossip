// Modified for Mando from vmd1/gossip.
package io.github.josuegalre.mando.ui.theme

import android.content.Context
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val Mint = Color(0xFF91E8C5)
private val Graphite = Color(0xFF101918)
private val Porcelain = Color(0xFFEFF8F3)
private val Petroleum = Color(0xFF20312E)

/** The app's accent, picked under Settings → Theme. [SYSTEM] follows the wallpaper (Material You, Android 12+). */
enum class Accent(val label: String, val color: Color, val ink: Color) {
    SYSTEM("System", Mint, Color(0xFF12604A)),
    MINT("Mint", Mint, Color(0xFF12604A)),
    ORANGE("Orange", Color(0xFFFFBA98), Color(0xFF8A390A)),
    BLUE("Blue", Color(0xFFA7CCFF), Color(0xFF22599C)),
    PURPLE("Purple", Color(0xFFD1BCFF), Color(0xFF644298)),
    GREEN("Green", Color(0xFFA4E39B), Color(0xFF27602B));
}

val warningInk: Color
    @Composable get() = if (isSystemInDarkTheme()) Color(0xFFFFD38A) else Color(0xFF805006)

/** The chosen [Accent], kept on this device only. */
class ThemeSettings private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("theme", Context.MODE_PRIVATE)
    private val _accent = MutableStateFlow(
        Accent.entries.firstOrNull { it.name == prefs.getString("accent", null) } ?: Accent.SYSTEM
    )
    val accent: StateFlow<Accent> = _accent

    fun setAccent(accent: Accent) {
        prefs.edit().putString("accent", accent.name).apply()
        _accent.value = accent
    }

    companion object {
        @Volatile private var instance: ThemeSettings? = null
        fun getInstance(context: Context): ThemeSettings = instance ?: synchronized(this) {
            instance ?: ThemeSettings(context.applicationContext).also { instance = it }
        }
    }
}

/** Wraps a screen in [MaterialExpressiveTheme] in the chosen [Accent]: the wallpaper's colours for [Accent.SYSTEM]
 *  where Android has them, else a scheme seeded from the accent. Follows the device's light/dark setting. */
@Composable
fun ConnectTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val accent by remember { ThemeSettings.getInstance(context) }.accent.collectAsState()
    val dark = isSystemInDarkTheme()
    val scheme = when {
        accent == Accent.SYSTEM && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme(
            primary = accent.color, onPrimary = Graphite,
            primaryContainer = Color(0xFF28423C), onPrimaryContainer = accent.color,
            secondary = accent.color, onSecondary = Graphite,
            secondaryContainer = Color(0xFF28423C), onSecondaryContainer = Porcelain,
            background = Graphite, onBackground = Porcelain, surface = Graphite, onSurface = Porcelain,
            surfaceVariant = Petroleum, onSurfaceVariant = Color(0xFFB4C9C2),
            surfaceContainerLowest = Graphite, surfaceContainerLow = Petroleum, surfaceContainer = Petroleum,
            surfaceContainerHigh = Color(0xFF28423C), surfaceContainerHighest = Color(0xFF39544B),
            outline = Color(0xFF94AAA3), outlineVariant = Color(0xFF425952)
        )
        else -> lightColorScheme(
            primary = accent.ink, onPrimary = Color.White,
            primaryContainer = accent.color, onPrimaryContainer = Graphite,
            secondary = accent.ink, onSecondary = Color.White,
            secondaryContainer = Color(0xFFD6ECE2), onSecondaryContainer = Graphite,
            background = Porcelain, onBackground = Graphite, surface = Porcelain, onSurface = Graphite,
            surfaceVariant = Color.White, onSurfaceVariant = Color(0xFF445C53),
            surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color.White,
            surfaceContainerHigh = Color(0xFFD6ECE2), surfaceContainerHighest = Color(0xFFC4DED2),
            outline = Color(0xFF536B63), outlineVariant = Color(0xFFC5D8D0)
        )
    }
    MaterialExpressiveTheme(colorScheme = scheme, content = content)
}
