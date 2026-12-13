package com.ecosync.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Subtle ambient radial canvas that gives Apple-style frosted glass cards depth and luminous edge separation.
 */
@Composable
fun GlassBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val isDark = isSystemInDarkTheme()
    val base = if (isDark) Color(0xFF0A0D14) else Color(0xFFF3F5FA)
    val haloPrimary = if (isDark) Color(0xFF1D4ED8).copy(alpha = 0.22f) else Color(0xFF93C5FD).copy(alpha = 0.28f)
    val haloSecondary = if (isDark) Color(0xFF0D9488).copy(alpha = 0.14f) else Color(0xFF99F6E4).copy(alpha = 0.22f)

    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(base)
                .background(
                    Brush.radialGradient(
                        colors = listOf(haloPrimary, Color.Transparent),
                        center = Offset(180f, 260f),
                        radius = 900f,
                    ),
                )
                .background(
                    Brush.radialGradient(
                        colors = listOf(haloSecondary, Color.Transparent),
                        center = Offset(920f, 1800f),
                        radius = 880f,
                    ),
                ),
            content = content,
        )
    }
}

fun segmentedGlassShape(index: Int, count: Int, outer: Dp = 24.dp, inner: Dp = 6.dp): Shape {
    if (count <= 1) return RoundedCornerShape(outer)
    return when (index) {
        0 -> RoundedCornerShape(topStart = outer, topEnd = outer, bottomStart = inner, bottomEnd = inner)
        count - 1 -> RoundedCornerShape(topStart = inner, topEnd = inner, bottomStart = outer, bottomEnd = outer)
        else -> RoundedCornerShape(inner)
    }
}

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(26.dp),
    tint: Color? = null,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val isDark = isSystemInDarkTheme()
    val baseFill = tint ?: if (isDark) {
        Color(0xFF1A202E).copy(alpha = 0.72f)
    } else {
        Color.White.copy(alpha = 0.76f)
    }
    val sheenTop = if (isDark) Color.White.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.45f)
    val sheenBottom = if (isDark) Color.White.copy(alpha = 0.01f) else Color.White.copy(alpha = 0.10f)
    val rimBrush = Brush.verticalGradient(
        colors = if (isDark) {
            listOf(
                Color.White.copy(alpha = 0.24f),
                Color.White.copy(alpha = 0.06f),
                Color.White.copy(alpha = 0.12f),
            )
        } else {
            listOf(
                Color.White.copy(alpha = 0.90f),
                Color.Black.copy(alpha = 0.06f),
                Color.White.copy(alpha = 0.70f),
            )
        },
    )

    val interactiveMod = if (onClick != null) {
        modifier
            .clip(shape)
            .clickable(enabled = enabled, onClick = onClick)
    } else {
        modifier.clip(shape)
    }

    CompositionLocalProvider(LocalContentColor provides contentColor) {
        Box(
            modifier = interactiveMod
                .background(baseFill, shape)
                .background(Brush.verticalGradient(listOf(sheenTop, sheenBottom)), shape)
                .border(width = 0.85.dp, brush = rimBrush, shape = shape),
            content = content,
        )
    }
}

@Composable
fun GlassFloatingBottomBar(
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    onScanQr: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDark = isSystemInDarkTheme()
    val scrimBottom = if (isDark) Color(0xFF0A0D14).copy(alpha = 0.97f) else Color(0xFFF3F5FA).copy(alpha = 0.97f)
    val dockFill = if (isDark) Color(0xFF232B3D).copy(alpha = 0.82f) else Color(0xFFE6ECF7).copy(alpha = 0.86f)
    val dockRim = Brush.verticalGradient(
        colors = if (isDark) {
            listOf(Color.White.copy(alpha = 0.28f), Color.White.copy(alpha = 0.08f))
        } else {
            listOf(Color.White.copy(alpha = 0.95f), Color.Black.copy(alpha = 0.08f))
        },
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    0.0f to Color.Transparent,
                    0.45f to scrimBottom,
                    1.0f to scrimBottom,
                ),
            )
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Floating frosted Glass Pill switcher: EcoSync | Settings
            Row(
                modifier = Modifier
                    .height(60.dp)
                    .clip(CircleShape)
                    .background(dockFill, CircleShape)
                    .border(0.9.dp, dockRim, CircleShape)
                    .padding(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                GlassNavTabItem(
                    selected = selectedTab == 0,
                    icon = EcoSyncIcons.MacLaptop,
                    label = "EcoSync",
                    onClick = { onSelectTab(0) },
                )
                GlassNavTabItem(
                    selected = selectedTab == 1,
                    icon = EcoSyncIcons.SettingsGear,
                    label = "Settings",
                    onClick = { onSelectTab(1) },
                )
            }

            // Floating Frosted QR Scan Button
            Surface(
                onClick = onScanQr,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.92f),
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = RoundedCornerShape(20.dp),
                shadowElevation = 8.dp,
                modifier = Modifier
                    .size(60.dp)
                    .border(
                        width = 0.9.dp,
                        brush = Brush.verticalGradient(
                            listOf(Color.White.copy(alpha = 0.42f), Color.White.copy(alpha = 0.12f)),
                        ),
                        shape = RoundedCornerShape(20.dp),
                    ),
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Icon(
                        imageVector = EcoSyncIcons.QrCode,
                        contentDescription = "Scan Mac QR",
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun GlassNavTabItem(
    selected: Boolean,
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    val isDark = isSystemInDarkTheme()
    val pillBg by animateColorAsState(
        targetValue = when {
            selected && isDark -> Color(0xFF0E131D).copy(alpha = 0.90f)
            selected && !isDark -> Color.White.copy(alpha = 0.96f)
            else -> Color.Transparent
        },
        animationSpec = tween(180),
        label = "navPillBg",
    )
    val fgColor by animateColorAsState(
        targetValue = if (selected) {
            if (isDark) Color.White else MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = tween(180),
        label = "navPillFg",
    )

    Row(
        modifier = Modifier
            .height(48.dp)
            .clip(CircleShape)
            .background(pillBg, CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = if (selected) 18.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = fgColor,
            modifier = Modifier.size(20.dp),
        )
        if (selected) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = fgColor,
                maxLines = 1,
            )
        }
    }
}
