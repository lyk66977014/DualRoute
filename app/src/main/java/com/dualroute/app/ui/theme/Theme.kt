package com.dualroute.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CellTower
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import com.dualroute.app.model.AppNetworkPolicy

private val FallbackLightColors = lightColorScheme(
    primary = Color(0xFF1A56DB),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDBEAFE),
    onPrimaryContainer = Color(0xFF0F2B6B),
    secondary = Color(0xFF0E7490),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCFFAFE),
    onSecondaryContainer = Color(0xFF083344),
    tertiary = Color(0xFF047857),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFD1FAE5),
    onTertiaryContainer = Color(0xFF064E3B),
    error = Color(0xFFDC2626),
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
    background = Color(0xFFF8FAFC),
    surface = Color(0xFFF8FAFC),
    surfaceVariant = Color(0xFFEFF3F8),
)

private val FallbackDarkColors = darkColorScheme(
    primary = Color(0xFF93C5FD),
    onPrimary = Color(0xFF0B2559),
    primaryContainer = Color(0xFF1E3A8A),
    onPrimaryContainer = Color(0xFFDBEAFE),
    secondary = Color(0xFF67E8F9),
    onSecondary = Color(0xFF083344),
    secondaryContainer = Color(0xFF155E75),
    onSecondaryContainer = Color(0xFFCFFAFE),
    tertiary = Color(0xFF6EE7B7),
    onTertiary = Color(0xFF022C22),
    tertiaryContainer = Color(0xFF065F46),
    onTertiaryContainer = Color(0xFFD1FAE5),
    error = Color(0xFFFCA5A5),
    errorContainer = Color(0xFF7F1D1D),
    onErrorContainer = Color(0xFFFEE2E2),
)

@Composable
fun DualRouteTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val ctx = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        }
        darkTheme -> FallbackDarkColors
        else -> FallbackLightColors
    }
    MaterialTheme(
        colorScheme = colorScheme,
        content = content,
    )
}

data class PolicyVisual(
    val icon: ImageVector,
    val containerColor: Color,
    val contentColor: Color,
)

fun policyVisualFor(policy: AppNetworkPolicy, colors: ColorScheme): PolicyVisual = when (policy) {
    AppNetworkPolicy.SYSTEM_DEFAULT -> PolicyVisual(
        icon = Icons.Rounded.Public,
        containerColor = colors.surfaceContainerHigh,
        contentColor = colors.onSurfaceVariant,
    )
    AppNetworkPolicy.WIFI_ONLY -> PolicyVisual(
        icon = Icons.Rounded.Wifi,
        containerColor = colors.primaryContainer,
        contentColor = colors.onPrimaryContainer,
    )
    AppNetworkPolicy.CELLULAR_ONLY -> PolicyVisual(
        icon = Icons.Rounded.SignalCellularAlt,
        containerColor = colors.tertiaryContainer,
        contentColor = colors.onTertiaryContainer,
    )
    AppNetworkPolicy.WIFI_FIRST -> PolicyVisual(
        icon = Icons.Rounded.SwapHoriz,
        containerColor = colors.secondaryContainer,
        contentColor = colors.onSecondaryContainer,
    )
    AppNetworkPolicy.CELLULAR_FIRST -> PolicyVisual(
        icon = Icons.Rounded.CellTower,
        containerColor = colors.secondaryContainer,
        contentColor = colors.onSecondaryContainer,
    )
    AppNetworkPolicy.BLOCK_ALL -> PolicyVisual(
        icon = Icons.Rounded.Block,
        containerColor = colors.errorContainer,
        contentColor = colors.onErrorContainer,
    )
}
