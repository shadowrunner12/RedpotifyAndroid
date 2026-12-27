package io.redpotify.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import io.redpotify.app.R
import io.redpotify.app.domain.model.ThemeMode

val RedpotifyCrimson = Color(0xFFE50914)
val RedpotifyCrimsonBright = Color(0xFFFF2B38)
val RedpotifyCrimsonMuted = Color(0xFF8C141A)
val ObsidianBg = Color(0xFF0A0A0C)
val ObsidianSurface = Color(0xFF141418)
val ObsidianSurfaceHigh = Color(0xFF1E1E24)
val AmoledBg = Color(0xFF000000)
val AmoledSurface = Color(0xFF0C0C0E)
val AmoledSurfaceHigh = Color(0xFF16161A)

val VazirmatnFamily = FontFamily(
    Font(R.font.vazirmatn_regular, FontWeight.Normal),
    Font(R.font.vazirmatn_medium, FontWeight.Medium),
    Font(R.font.vazirmatn_bold, FontWeight.Bold)
)

val RedpotifyTypography = Typography(
    displaySmall = TextStyle(fontFamily = VazirmatnFamily, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 36.sp),
    headlineMedium = TextStyle(fontFamily = VazirmatnFamily, fontWeight = FontWeight.Bold, fontSize = 24.sp, lineHeight = 32.sp),
    headlineSmall = TextStyle(fontFamily = VazirmatnFamily, fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 28.sp),
    titleLarge = TextStyle(fontFamily = VazirmatnFamily, fontWeight = FontWeight.Bold, fontSize = 18.sp, lineHeight = 24.sp),
    titleMedium = TextStyle(fontFamily = VazirmatnFamily, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontFamily = VazirmatnFamily, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontFamily = VazirmatnFamily, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontFamily = VazirmatnFamily, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 19.sp),
    bodySmall = TextStyle(fontFamily = VazirmatnFamily, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontFamily = VazirmatnFamily, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp),
    labelMedium = TextStyle(fontFamily = VazirmatnFamily, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 15.sp),
    labelSmall = TextStyle(fontFamily = VazirmatnFamily, fontWeight = FontWeight.Medium, fontSize = 10.sp, lineHeight = 14.sp)
)

private val DarkColorScheme = darkColorScheme(
    primary = RedpotifyCrimson,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF42080B),
    onPrimaryContainer = Color(0xFFFFDADA),
    secondary = Color(0xFFE0B8BA),
    onSecondary = Color(0xFF281214),
    secondaryContainer = Color(0xFF2A181A),
    onSecondaryContainer = Color(0xFFF5D8DA),
    tertiary = Color(0xFFFF5A63),
    onTertiary = Color.White,
    background = ObsidianBg,
    onBackground = Color(0xFFF5F5F7),
    surface = ObsidianSurface,
    onSurface = Color(0xFFF5F5F7),
    surfaceVariant = ObsidianSurfaceHigh,
    onSurfaceVariant = Color(0xFFB0B0BA),
    surfaceContainerLow = Color(0xFF101014),
    surfaceContainer = ObsidianSurface,
    surfaceContainerHigh = ObsidianSurfaceHigh,
    outline = Color(0xFF2C2C34),
    outlineVariant = Color(0xFF22222A),
    error = Color(0xFFFF5252),
    onError = Color.White
)

private val AmoledColorScheme = DarkColorScheme.copy(
    background = AmoledBg,
    surface = AmoledSurface,
    surfaceVariant = AmoledSurfaceHigh,
    surfaceContainerLow = AmoledBg,
    surfaceContainer = AmoledSurface,
    surfaceContainerHigh = AmoledSurfaceHigh
)

private val LightColorScheme = lightColorScheme(
    primary = RedpotifyCrimson,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDADA),
    onPrimaryContainer = Color(0xFF410004),
    secondary = Color(0xFF5D3F41),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF7E4E5),
    onSecondaryContainer = Color(0xFF2C1517),
    background = Color(0xFFFAFAFC),
    onBackground = Color(0xFF121216),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF121216),
    surfaceVariant = Color(0xFFF0F0F4),
    onSurfaceVariant = Color(0xFF555562),
    outline = Color(0xFFDADAE2),
    error = Color(0xFFBA1A1A),
    onError = Color.White
)

@Composable
fun RedpotifyTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    content: @Composable () -> Unit
) {
    val scheme = when (themeMode) {
        ThemeMode.DARK -> DarkColorScheme
        ThemeMode.AMOLED -> AmoledColorScheme
        ThemeMode.LIGHT -> LightColorScheme
    }
    MaterialTheme(
        colorScheme = scheme,
        typography = RedpotifyTypography,
        content = content
    )
}
