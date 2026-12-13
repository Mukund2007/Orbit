package com.ecosync.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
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
    primary = Color(0xFF2563EB),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDBEAFE),
    onPrimaryContainer = Color(0xFF1E3A8A),
    secondary = Color(0xFF0F766E),
    background = Color(0xFFF6F7FA),
    surface = Color(0xFFF6F7FA),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFF0F2F7),
    surfaceContainerHigh = Color(0xFFE7EAF2),
    surfaceVariant = Color(0xFFE2E8F0),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8AB4F8),
    onPrimary = Color(0xFF0A192F),
    primaryContainer = Color(0xFF1D3557),
    onPrimaryContainer = Color(0xFFD6E6FF),
    secondary = Color(0xFF5EEAD4),
    background = Color(0xFF0E1015),
    surface = Color(0xFF0E1015),
    surfaceContainerLow = Color(0xFF161922),
    surfaceContainer = Color(0xFF1C202B),
    surfaceContainerHigh = Color(0xFF232836),
    surfaceVariant = Color(0xFF252A38),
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
    val colorScheme = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val ctx = LocalContext.current
        if (darkTheme) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
    } else {
        if (darkTheme) DarkColors else LightColors
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = EcoSyncTypography,
        content = content,
    )
}
