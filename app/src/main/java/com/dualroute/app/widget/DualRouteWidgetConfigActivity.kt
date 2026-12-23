package com.dualroute.app.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dualroute.app.ui.theme.DualRouteTheme

class DualRouteWidgetConfigActivity : ComponentActivity() {

    private var appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setResult(RESULT_CANCELED)

        appWidgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID,
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        val initial = DualRouteWidgetPrefs.load(this, appWidgetId)

        setContent {
            DualRouteTheme {
                WidgetConfigScreen(
                    initial = initial,
                    onCancel = { finish() },
                    onSave = { updated ->
                        DualRouteWidgetPrefs.save(this, appWidgetId, updated)
                        val mgr = AppWidgetManager.getInstance(this)
                        DualRouteWidgetUpdater.updateIds(this, mgr, intArrayOf(appWidgetId))
                        setResult(
                            RESULT_OK,
                            Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId),
                        )
                        finish()
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WidgetConfigScreen(
    initial: WidgetRowPrefs,
    onCancel: () -> Unit,
    onSave: (WidgetRowPrefs) -> Unit,
) {
    var mode by remember { mutableStateOf(initial.mode) }
    var showHeader by remember { mutableStateOf(initial.showHeader) }
    var showWifi by remember { mutableStateOf(initial.showWifi) }
    var showCellular by remember { mutableStateOf(initial.showCellular) }
    var showProxy by remember { mutableStateOf(initial.showProxy) }

    val customValid = showHeader || showWifi || showCellular || showProxy

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("配置双网路由桌面小组件", fontWeight = FontWeight.SemiBold) })
        },
    ) { innerPadding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Text(
                text = "支持 4×2 标准与 2 行精简尺寸，并自动适配系统 Material You 动态取色。亮屏运行时低频同步流量，熄屏 0 唤醒。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(vertical = 6.dp)) {
                    WidgetLayoutMode.entries.forEachIndexed { idx, item ->
                        if (idx > 0) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { mode = item }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            RadioButton(selected = mode == item, onClick = { mode = item })
                            Column(Modifier.padding(start = 8.dp)) {
                                Text(
                                    text = item.labelZh,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = item.descZh,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            if (mode == WidgetLayoutMode.CUSTOM) {
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Text(
                            text = "自定义显示行",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(4.dp))
                        RowToggleItem("顶栏（运行状态 + 启停 + 刷新）", showHeader) { showHeader = it }
                        RowToggleItem("Wi-Fi 行（出口 IP + 流量）", showWifi) { showWifi = it }
                        RowToggleItem("漫游 / 数据行（出口 IP + 流量）", showCellular) { showCellular = it }
                        RowToggleItem("代理行（当前主节点 + 延迟）", showProxy) { showProxy = it }
                    }
                }
            }

            Spacer(Modifier.height(6.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) {
                    Text("取消")
                }
                Button(
                    onClick = {
                        onSave(
                            WidgetRowPrefs(
                                mode = mode,
                                showHeader = showHeader,
                                showWifi = showWifi,
                                showCellular = showCellular,
                                showProxy = showProxy,
                            ),
                        )
                    },
                    enabled = mode != WidgetLayoutMode.CUSTOM || customValid,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("应用到桌面")
                }
            }
        }
    }
}

@Composable
private fun RowToggleItem(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 6.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
