package app.mindspen.android.ui

import android.content.Context
import android.graphics.Color as AndroidColor
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val Brand = Color(0xFF2E6B5E)

/** Motyw kolorystyczny (wybór w menu ☰ → Motyw); zapamiętany na tym telefonie. */
enum class ThemeMode(val label: String, val hint: String) {
    SYSTEM("Zgodny z systemem", "Jasny albo ciemny — tak jak w ustawieniach telefonu"),
    LIGHT("Jasny", "Zawsze jasny"),
    DARK("Ciemny", "Zawsze ciemny"),
    GRAPHITE("Grafitowy", "Ciemny, neutralne szarości z fioletowym akcentem"),
    SEPIA("Sepia", "Ciepły papier, łagodny dla oczu wieczorem"),
    BLACK("Czarny", "Prawdziwa czerń — oszczędza baterię na ekranach OLED");

    fun isDark(systemDark: Boolean) = when (this) {
        SYSTEM -> systemDark
        DARK, GRAPHITE, BLACK -> true
        LIGHT, SEPIA -> false
    }
}

/** Zapamiętany motyw (SharedPreferences — ustawienie urządzenia, nie konta). */
class ThemeStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _mode = MutableStateFlow(
        runCatching { ThemeMode.valueOf(prefs.getString("theme", null) ?: "SYSTEM") }.getOrDefault(ThemeMode.SYSTEM),
    )
    val mode: StateFlow<ThemeMode> = _mode

    fun set(mode: ThemeMode) {
        prefs.edit().putString("theme", mode.name).apply()
        _mode.value = mode
    }
}

/** Sepia: ciepły papier. */
private val SepiaColors = lightColorScheme(
    primary = Color(0xFF8A5A2B), onPrimary = Color.White,
    primaryContainer = Color(0xFFEFD9BC), onPrimaryContainer = Color(0xFF3B2410),
    secondary = Color(0xFF7A6A55), secondaryContainer = Color(0xFFEFE2CC), onSecondaryContainer = Color(0xFF3B2F22),
    tertiary = Color(0xFF6B6A2F), tertiaryContainer = Color(0xFFEDE9C2),
    background = Color(0xFFF4ECD8), onBackground = Color(0xFF3B2F22),
    surface = Color(0xFFF7F0DF), onSurface = Color(0xFF3B2F22),
    surfaceVariant = Color(0xFFEADFC8), onSurfaceVariant = Color(0xFF6E5F4B),
    surfaceContainerLowest = Color(0xFFFBF6EA), surfaceContainerLow = Color(0xFFF7F0DF),
    surfaceContainer = Color(0xFFF1E8D3), surfaceContainerHigh = Color(0xFFEDE3CC), surfaceContainerHighest = Color(0xFFE8DDC4),
    outline = Color(0xFFA8977C), outlineVariant = Color(0xFFDCCFB4),
)

/**
 * Grafitowy: neutralne szarości i fioletowy akcent, te same kolory co w wersji web (styles.css). `primaryContainer` to
 * przycisk nowej notatki — zielony.
 */
private val GraphiteColors = darkColorScheme(
    primary = Color(0xFF8390FF), onPrimary = Color(0xFF141414),
    primaryContainer = Color(0xFF5FC767), onPrimaryContainer = Color(0xFF141414),
    secondary = Color(0xFFB3B2B1), onSecondary = Color(0xFF141414),
    secondaryContainer = Color(0xFF343332), onSecondaryContainer = Color(0xFFF9F8F8),
    tertiary = Color(0xFFF9CB45), onTertiary = Color(0xFF141414),
    tertiaryContainer = Color(0xFF4D4426), onTertiaryContainer = Color(0xFFF9E7B0),
    background = Color(0xFF141414), onBackground = Color(0xFFE6E6E6),
    surface = Color(0xFF141414), onSurface = Color(0xFFE6E6E6),
    surfaceTint = Color(0xFFE6E6E6), // paski uniesione nad tło: szare, a nie fioletowe
    surfaceVariant = Color(0xFF343332), onSurfaceVariant = Color(0xFFB3B2B1),
    surfaceContainerLowest = Color(0xFF0F0F0F), surfaceContainerLow = Color(0xFF262626),
    surfaceContainer = Color(0xFF262626), surfaceContainerHigh = Color(0xFF2C2B2B), surfaceContainerHighest = Color(0xFF343332),
    error = Color(0xFFFF9D94), onError = Color(0xFF141414),
    outline = Color(0xFF7A7877), outlineVariant = Color(0xFF41403F),
)

/** Czarny: prawdziwa czerń (OLED), z kolorami z tapety na Androidzie 12+. */
private fun black(base: ColorScheme) = base.copy(
    background = Color.Black, surface = Color.Black,
    surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF080A09),
    surfaceContainer = Color(0xFF0D100F), surfaceContainerHigh = Color(0xFF141817), surfaceContainerHighest = Color(0xFF1B201E),
)

@Composable
fun MindsPenTheme(mode: ThemeMode = ThemeMode.SYSTEM, content: @Composable () -> Unit) {
    val dark = mode.isDark(isSystemInDarkTheme())
    val context = LocalContext.current
    val dynamic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val darkBase = if (dynamic) dynamicDarkColorScheme(context) else darkColorScheme(primary = Color(0xFF8FD1BF))
    val colors = when (mode) {
        ThemeMode.GRAPHITE -> GraphiteColors
        ThemeMode.SEPIA -> SepiaColors
        ThemeMode.BLACK -> black(darkBase)
        else -> if (dark) darkBase else if (dynamic) dynamicLightColorScheme(context) else lightColorScheme(primary = Brand)
    }
    MaterialTheme(colorScheme = colors, content = content)
}

/**
 * Motyw dla ekranu aktywności: kolory i ikony paska stanu (jasne na ciemnym motywie, ciemne na jasnym),
 * także gdy motyw różni się od ustawienia systemu.
 */
@Composable
fun ComponentActivity.MindsPenScreen(store: ThemeStore, content: @Composable () -> Unit) {
    val mode by store.mode.collectAsState()
    val dark = mode.isDark(isSystemInDarkTheme())
    LaunchedEffect(dark) {
        val transparent = AndroidColor.TRANSPARENT
        val style = if (dark) SystemBarStyle.dark(transparent) else SystemBarStyle.light(transparent, transparent)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    }
    MindsPenTheme(mode, content)
}
