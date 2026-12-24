package com.dualroute.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
internal fun SlidingChoices(
    labels: List<String>, selected: Int, modifier: Modifier = Modifier,
    enabled: (Int) -> Boolean = { true }, onSelect: (Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.fillMaxWidth().background(colors.surfaceContainerHigh, CircleShape).padding(4.dp)) {
        if (selected in labels.indices) {
            val position by animateFloatAsState(selected.toFloat(), tween(255), label = "choice")
            BoxWithConstraints(Modifier.matchParentSize()) {
                val step = constraints.maxWidth.toFloat() / labels.size
                Box(Modifier.fillMaxHeight().fillMaxWidth(1f / labels.size)
                    .offset { IntOffset((position * step).roundToInt(), 0) }
                    .background(colors.primary, CircleShape))
            }
        }
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).selectableGroup()) {
            labels.forEachIndexed { index, label ->
                val active = selected == index
                val available = enabled(index)
                Box(Modifier.weight(1f).heightIn(min = 48.dp).fillMaxHeight().clip(CircleShape)
                    .selectable(active, available, Role.RadioButton) { onSelect(index) }
                    .padding(horizontal = 2.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
                    Text(label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = when {
                            active -> colors.onPrimary
                            available -> colors.onSurfaceVariant
                            else -> colors.onSurface.copy(alpha = 0.38f)
                        })
                }
            }
        }
    }
}
