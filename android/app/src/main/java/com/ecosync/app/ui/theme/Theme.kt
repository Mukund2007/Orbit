package com.ecosync.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object EcoSyncColors {
    val ConnectedGreen = Color(0xFF22C55E)
    val ConnectedContainerLight = Color(0xFFDCFCE7)
    val ConnectedContainerDark = Color(0xFF143521)

    val WarningAmber = Color(0xFFF59E0B)
    val WarningContainerLight = Color(0xFFFEF3C7)
    val WarningContainerDark = Color(0xFF452408)

    val ErrorRed = Color(0xFFEF4444)
}

private val LightColors = lightColorScheme(
    primary = Color(0xFF006D60), onPrimary = Color.White,
    primaryContainer = Color(0xFFB3F5E5), onPrimaryContainer = Color(0xFF063F3A),
    secondary = Color(0xFF465B78), secondaryContainer = Color(0xFFE0EAF4),
    onSecondaryContainer = Color(0xFF213650),
    background = Color(0xFFF1F5F8), surface = Color(0xFFF1F5F8),
    onSurface = Color(0xFF101F32), onSurfaceVariant = Color(0xFF4D6074),
    surfaceContainerLow = Color.White, surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFE5EDF3), surfaceContainerHighest = Color(0xFFD9E4EC),
    surfaceVariant = Color(0xFFE7EFF3), outlineVariant = Color(0xFFC5D2DF),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF70EFD6), onPrimary = Color(0xFF082621),
    primaryContainer = Color(0xFF163B3E), onPrimaryContainer = Color(0xFF9AF7E4),
    secondary = Color(0xFFA8BDFF), secondaryContainer = Color(0xFF22334B),
    onSecondaryContainer = Color(0xFFDCE7FF),
    background = Color(0xFF0A1018), surface = Color(0xFF0A1018),
    onSurface = Color(0xFFF2F6FC), onSurfaceVariant = Color(0xFFA4B6CB),
    surfaceContainerLow = Color(0xFF111824), surfaceContainer = Color(0xFF141B26),
    surfaceContainerHigh = Color(0xFF1C2837), surfaceContainerHighest = Color(0xFF28384C),
    surfaceVariant = Color(0xFF1C2A3B), outlineVariant = Color(0xFF415267),
)

private val EcoSyncTypography = Typography(
    headlineSmall = Typography().headlineSmall.copy(
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.4).sp,
    ),
    titleLarge = Typography().titleLarge.copy(
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.25).sp,
    ),
    titleMedium = Typography().titleMedium.copy(
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.1).sp,
    ),
    titleSmall = Typography().titleSmall.copy(
        fontWeight = FontWeight.SemiBold,
    ),
    labelMedium = Typography().labelMedium.copy(
        letterSpacing = 0.25.sp,
    ),
)

@Composable
fun EcoSyncTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) DarkColors else LightColors

    MaterialTheme(
        colorScheme = colorScheme,
        typography = EcoSyncTypography,
        content = content,
    )
}
