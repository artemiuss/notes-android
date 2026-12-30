package io.github.artemiuss.notes.ui

import android.app.Activity
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

// The roles from design/mockups/mockups.css. The few that the mockups do not use come from the same tonal palettes.
internal val LightColors = lightColorScheme(
    primary = Color(0xFF076B5B),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFA0F2DD),
    onPrimaryContainer = Color(0xFF005144),
    inversePrimary = Color(0xFF84D6C2),
    secondary = Color(0xFF4B635C),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCDE8DF),
    onSecondaryContainer = Color(0xFF334B45),
    tertiary = Color(0xFF436278),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFC8E6FF),
    onTertiaryContainer = Color(0xFF2A4A5F),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF93000A),
    background = Color(0xFFF5FBF7),
    onBackground = Color(0xFF171D1B),
    surface = Color(0xFFF5FBF7),
    onSurface = Color(0xFF171D1B),
    surfaceVariant = Color(0xFFDBE5E0),
    onSurfaceVariant = Color(0xFF3F4946),
    surfaceTint = Color(0xFF076B5B),
    surfaceBright = Color(0xFFF5FBF7),
    surfaceDim = Color(0xFFD5DBD8),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFEFF5F1),
    surfaceContainer = Color(0xFFE9EFEC),
    surfaceContainerHigh = Color(0xFFE3EAE6),
    surfaceContainerHighest = Color(0xFFDEE4E0),
    outline = Color(0xFF6F7976),
    outlineVariant = Color(0xFFBFC9C4),
    inverseSurface = Color(0xFF2B3230),
    inverseOnSurface = Color(0xFFECF2EE),
)

internal val DarkColors = darkColorScheme(
    primary = Color(0xFF84D6C2),
    onPrimary = Color(0xFF00382E),
    primaryContainer = Color(0xFF005144),
    onPrimaryContainer = Color(0xFFA0F2DD),
    inversePrimary = Color(0xFF076B5B),
    secondary = Color(0xFFB1CCC4),
    onSecondary = Color(0xFF1D352F),
    secondaryContainer = Color(0xFF334B45),
    onSecondaryContainer = Color(0xFFCDE8DF),
    tertiary = Color(0xFFAACBE4),
    onTertiary = Color(0xFF113348),
    tertiaryContainer = Color(0xFF2A4A5F),
    onTertiaryContainer = Color(0xFFC8E6FF),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF0E1513),
    onBackground = Color(0xFFDEE4E0),
    surface = Color(0xFF0E1513),
    onSurface = Color(0xFFDEE4E0),
    surfaceVariant = Color(0xFF3F4946),
    onSurfaceVariant = Color(0xFFBFC9C4),
    surfaceTint = Color(0xFF84D6C2),
    surfaceBright = Color(0xFF343B39),
    surfaceDim = Color(0xFF0E1513),
    surfaceContainerLowest = Color(0xFF090F0E),
    surfaceContainerLow = Color(0xFF171D1B),
    surfaceContainer = Color(0xFF1B211F),
    surfaceContainerHigh = Color(0xFF252B29),
    surfaceContainerHighest = Color(0xFF303634),
    outline = Color(0xFF89938F),
    outlineVariant = Color(0xFF3F4946),
    inverseSurface = Color(0xFFDEE4E0),
    inverseOnSurface = Color(0xFF2B3230),
)

/** For the marks of Markdown: quieter than the text, but still readable, also on the backgrounds of the editor. */
internal val ColorScheme.mark: Color get() = lerp(outline, onSurfaceVariant, 0.5f)

/** The mockups use the Material sizes without the extra letter spacing, which costs space in Russian. */
private val NotesTypography = Typography().run {
    fun TextStyle.tight() = copy(letterSpacing = 0.sp)
    copy(
        titleMedium = titleMedium.tight(),
        bodyLarge = bodyLarge.tight(),
        bodyMedium = bodyMedium.tight(),
        bodySmall = bodySmall.tight(),
        labelMedium = labelMedium.tight(),
    )
}

/** The density of all lists. */
val LocalCompact = staticCompositionLocalOf { false }

@Composable
fun NotesTheme(dark: Boolean, content: @Composable () -> Unit) {
    val view = LocalView.current
    // The theme can differ from the one of the system, which edge-to-edge goes by.
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).run {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    MaterialTheme(if (dark) DarkColors else LightColors, typography = NotesTypography, content = content)
}
