package com.dualroute.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.dualroute.app.model.AppNetworkPolicy

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppPolicyFilters(
    category: AppCategory,
    subfilter: AppNetworkPolicy?,
    resultCount: Int,
    onCategorySelected: (AppCategory) -> Unit,
    onSubfilterSelected: (AppNetworkPolicy?) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val options = category.options()
    val categories = AppCategory.entries
    val categoryLabels = categories.map { if (it == AppCategory.SYSTEM) "默认" else it.label }
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val count = "$resultCount 个应用"
    val segments = if (options.isEmpty()) emptyList() else listOf(null) + options
    val segmentLabels = segments.map { option ->
        when (option) {
            null -> "全部"
            AppNetworkPolicy.CELLULAR_ONLY -> "仅数据"
            AppNetworkPolicy.WIFI_ONLY -> "仅 Wi-Fi"
            else -> "优先"
        }
    }
    fun textWidth(text: String, style: TextStyle) = with(density) {
        textMeasurer.measure(AnnotatedString(text), style = style, maxLines = 1).size.width.toDp()
    }
    val tabWidths = categoryLabels.map { maxOf(48.dp, textWidth(it, typography.titleSmall) + 8.dp) }
    val tabContentWidth = tabWidths.fold(0.dp) { total, width -> total + width }
    val segmentWidth = (segmentLabels.maxOfOrNull {
        maxOf(66.dp, textWidth(it, typography.labelLarge) + 12.dp)
    } ?: 0.dp) * segments.size + 8.dp

    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (tabWidths.max() * categories.size <= maxWidth) {
                PrimaryTabRow(
                    selectedTabIndex = category.ordinal,
                    containerColor = Color.Transparent,
                    contentColor = colors.primary,
                    divider = {},
                ) {
                    categories.forEachIndexed { index, item ->
                        CategoryTab(categoryLabels[index], category == item, { onCategorySelected(item) })
                    }
                }
            } else {
                val center = (tabWidths.take(category.ordinal).sumOf { it.value.toDouble() }.toFloat() +
                    tabWidths[category.ordinal].value / 2) / tabContentWidth.value
                val progress by animateFloatAsState(center, tween(210), label = "category")
                Row(
                    Modifier.horizontalScroll(rememberScrollState())
                        .width(maxOf(maxWidth, tabContentWidth))
                        .drawBehind {
                            val x = (if (layoutDirection == LayoutDirection.Rtl) 1f - progress else progress) * size.width
                            drawRoundRect(colors.primary, Offset(x - 12.dp.toPx(), size.height - 3.dp.toPx()),
                                Size(24.dp.toPx(), 3.dp.toPx()), CornerRadius(1.5.dp.toPx()))
                        }.selectableGroup(),
                ) {
                    categories.forEachIndexed { index, item ->
                        CategoryTab(
                            categoryLabels[index], category == item, { onCategorySelected(item) },
                            modifier = Modifier.weight(tabWidths[index].value),
                        )
                    }
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val availableWidth = maxWidth
            val countLabel: @Composable (Modifier) -> Unit = { modifier ->
                Text(
                    count,
                    modifier = modifier.padding(vertical = 8.dp),
                    style = typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            val segmentControl: @Composable (Modifier) -> Unit = { modifier ->
                if (segments.isNotEmpty()) {
                    SlidingChoices(segmentLabels, segments.indexOf(subfilter), modifier) {
                        onSubfilterSelected(segments[it])
                    }
                }
            }
            if (segments.isEmpty() || textWidth(count, typography.bodyMedium) + 8.dp + segmentWidth <= availableWidth) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    countLabel(Modifier.weight(1f))
                    segmentControl(Modifier.width(segmentWidth))
                }
            } else {
                Column(Modifier.fillMaxWidth()) {
                    countLabel(Modifier)
                    androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                        segmentControl(Modifier.horizontalScroll(rememberScrollState()).width(segmentWidth))
                    }
                }
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CategoryTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Tab(
        selected = selected,
        onClick = onClick,
        modifier = modifier,
        selectedContentColor = MaterialTheme.colorScheme.primary,
        unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            Text(label, style = MaterialTheme.typography.titleSmall, maxLines = 1, softWrap = false)
        }
    }
}
