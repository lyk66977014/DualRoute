package com.dualroute.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import kotlin.math.ceil
import kotlin.math.roundToInt
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.dualroute.app.model.*

@Composable
internal fun GroupModeMenu(count: String, mode: AppListMode, change: (AppListMode) -> Unit, modifier: Modifier) {
    var menu by remember { mutableStateOf(false) }
    Column(modifier.clickable { menu = true }.heightIn(min = 48.dp), verticalArrangement = Arrangement.Center) {
        Text(count, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(mode.title, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
            Icon(Icons.Rounded.ArrowDropDown, "列表显示方式", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, shape = MaterialTheme.shapes.large) {
            AppListMode.entries.forEach { item ->
                DropdownMenuItem(text = { Text(item.title) },
                    leadingIcon = { if (mode == item) Icon(Icons.Rounded.Check, "当前选择") },
                    onClick = { menu = false; change(item) })
            }
        }
    }
}

// One reveal edge per group. Subsequent headers and rows move by the same
// measured height, without independent placement springs or disappearing ghosts.
internal class SectionMotion(val progress: State<Float>, private val size: Int, viewportRows: Int) {
    private val span = minOf(size, viewportRows)
    val count by derivedStateOf(structuralEqualityPolicy()) {
        if (progress.value >= 1f) size else ceil(progress.value * span).toInt().coerceIn(0, span)
    }

    fun fraction(index: Int) = if (progress.value >= 1f) 1f else (progress.value * span - index).coerceIn(0f, 1f)
}

internal fun Modifier.sectionBody(motion: SectionMotion, index: Int): Modifier {
    if (index != motion.count - 1) return this
    return clip(RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp))
        .layout { measurable, constraints ->
            val row = measurable.measure(constraints)
            layout(row.width, (row.height * motion.fraction(index)).roundToInt()) { row.placeRelative(0, 0) }
        }
}

@Composable
internal fun sectionMotion(expanded: Boolean, size: Int): SectionMotion {
    val progress = animateFloatAsState(if (expanded) 1f else 0f, tween(205), label = "section")
    // Beyond one screen, leave the remaining rows to LazyColumn as usual.
    val viewportRows = LocalWindowInfo.current.containerSize.height / with(LocalDensity.current) { 48.dp.roundToPx() } + 2
    return remember(progress, size, viewportRows) { SectionMotion(progress, size, viewportRows) }
}

@Composable
internal fun SectionHeaderSurface(motion: SectionMotion, modifier: Modifier, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val fraction = motion.progress.value
    val bottom = 20.dp * (1f - fraction)
    Surface(modifier.fillMaxWidth(), color = lerp(colors.surfaceContainer, colors.secondaryContainer, fraction),
        shape = RoundedCornerShape(20.dp, 20.dp, bottom, bottom), content = content)
}

@Composable
internal fun FoldArrow(motion: SectionMotion, expanded: Boolean) {
    Icon(Icons.Rounded.ExpandMore, if (expanded) "收起" else "展开",
        Modifier.graphicsLayer { rotationZ = 180f * motion.progress.value },
        tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun AppSectionHeader(rule: AppRoutingRule, names: Map<String,String>, expanded: Boolean, motion: SectionMotion,
    detail: String, locked: Boolean, all: Boolean, toggle: () -> Unit, select: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    SectionHeaderSurface(motion, Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable(onClick = toggle)
                .padding(start = 12.dp, top = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PolicyPills(rule.policy, summarizeAppPolicy(rule, true, names))
                Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            if (!locked) TextButton(onClick = select, contentPadding = PaddingValues(horizontal = 5.dp)) {
                Text(if (all) "取消全选" else "全选", style = MaterialTheme.typography.labelMedium)
            }
            IconButton(toggle) {
                FoldArrow(motion, expanded)
            }
        }
    }
}
