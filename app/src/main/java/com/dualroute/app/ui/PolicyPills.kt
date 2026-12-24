package com.dualroute.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dualroute.app.model.AppNetworkPolicy

@Composable
internal fun PolicyPills(policy: AppNetworkPolicy, summary: AppPolicySummary) {
    val primary = when (policy) {
        AppNetworkPolicy.WIFI_ONLY -> "仅 ${summary.primary}"
        AppNetworkPolicy.CELLULAR_ONLY -> "仅移动数据" + summary.primary.removePrefix("数据")
        else -> summary.primary
    }
    val backup = summary.backup
    val category = policy.category()
    if (backup == null) {
        PolicyPill(category, primary, false)
        return
    }
    val arrowColor = MaterialTheme.colorScheme.onSurfaceVariant
    Layout(
        modifier = Modifier.clearAndSetSemantics { contentDescription = "主网络 $primary，备用网络 $backup" },
        content = {
            PolicyPill(category, primary, false)
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(15.dp), tint = arrowColor)
            PolicyPill(if (category == AppCategory.WIFI) AppCategory.DATA else AppCategory.WIFI, backup, true)
        },
    ) { children, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val gap = 4.dp.roundToPx()
        val first = children[0].measure(loose)
        val arrow = children[1].measure(loose)
        val indent = arrow.width + gap
        val last = children[2].measure(loose.copy(maxWidth = (loose.maxWidth - indent).coerceAtLeast(0)))
        val inlineWidth = first.width + gap + indent + last.width
        val wrap = inlineWidth > loose.maxWidth
        val rowHeight = maxOf(last.height, arrow.height)
        val width = if (wrap) maxOf(first.width, indent + last.width) else inlineWidth
        val height = if (wrap) first.height + gap + rowHeight else maxOf(first.height, rowHeight)
        layout(width.coerceIn(constraints.minWidth, constraints.maxWidth), height.coerceIn(constraints.minHeight, constraints.maxHeight)) {
            first.placeRelative(0, if (wrap) 0 else (height - first.height) / 2)
            val x = if (wrap) 0 else first.width + gap
            val center = if (wrap) first.height + gap + rowHeight / 2 else height / 2
            arrow.placeRelative(x, center - arrow.height / 2)
            last.placeRelative(x + indent, center - last.height / 2)
        }
    }
}

@Composable
internal fun PolicyPill(category: AppCategory, label: String, backup: Boolean) {
    val colors = MaterialTheme.colorScheme
    val (bg, fg) = when {
        category == AppCategory.FIREWALL -> colors.errorContainer to colors.onErrorContainer
        backup || category == AppCategory.SYSTEM -> colors.surfaceContainerHighest to colors.onSurfaceVariant
        else -> colors.primaryContainer to colors.onPrimaryContainer
    }
    Row(
        Modifier.background(bg, CircleShape).padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        NetworkGlyph(category, fg)
        Text(label, color = fg, style = MaterialTheme.typography.labelMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
@Composable
internal fun NetworkGlyph(category: AppCategory, fg: androidx.compose.ui.graphics.Color) {
    val icon = Modifier.size(14.dp)
    if (category == AppCategory.DATA) {
        Canvas(icon) {
            val unit = size.width / 16f
            repeat(4) { i ->
                val h = (4 + 3 * i) * unit
                drawRoundRect(fg, Offset((1 + i * 4) * unit, size.height - unit - h),
                    Size(2.6f * unit, h), CornerRadius(unit))
            }
        }
    } else {
        val image = when (category) {
            AppCategory.WIFI -> Icons.Rounded.Wifi
            AppCategory.FIREWALL -> Icons.Rounded.Block
            else -> Icons.Rounded.Language
        }
        Icon(image, null, icon, tint = fg)
    }
}
