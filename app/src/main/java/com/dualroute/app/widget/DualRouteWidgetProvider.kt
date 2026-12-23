package com.dualroute.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import com.dualroute.app.R
import com.dualroute.app.ui.MainActivity
import com.dualroute.app.vpn.DualRouteVpnService
import com.dualroute.app.vpn.ServiceUiState

class DualRouteWidgetProvider : AppWidgetProvider() {

    companion object {
        const val ACTION_TOGGLE_VPN = "com.dualroute.app.widget.ACTION_TOGGLE_VPN"
        const val ACTION_REFRESH = "com.dualroute.app.widget.ACTION_REFRESH"
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        DualRouteWidgetUpdater.updateIds(context, appWidgetManager, appWidgetIds)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        DualRouteWidgetUpdater.updateIds(context, appWidgetManager, intArrayOf(appWidgetId))
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            DualRouteWidgetPrefs.delete(context, id)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_TOGGLE_VPN -> {
                val running = DualRouteVpnService.uiState.value.running
                if (running) {
                    DualRouteVpnService.stop(context.applicationContext)
                } else {
                    val consent = VpnService.prepare(context.applicationContext)
                    if (consent == null) {
                        DualRouteVpnService.start(context.applicationContext)
                    } else {
                        val launch = Intent(context, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(launch)
                    }
                }
                DualRouteWidgetUpdater.requestUpdate(context.applicationContext)
            }
            ACTION_REFRESH -> {
                if (DualRouteVpnService.uiState.value.running) {
                    DualRouteVpnService.probeExitIps(context.applicationContext)
                }
                DualRouteWidgetUpdater.requestUpdate(context.applicationContext)
            }
        }
    }
}

object DualRouteWidgetUpdater {

    fun hasAnyWidgets(context: Context): Boolean {
        val mgr = AppWidgetManager.getInstance(context)
        val ids = mgr.getAppWidgetIds(ComponentName(context, DualRouteWidgetProvider::class.java))
        return ids.isNotEmpty()
    }

    fun requestUpdate(context: Context) {
        runCatching {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, DualRouteWidgetProvider::class.java))
            if (ids.isEmpty()) return
            updateIds(context, mgr, ids)
        }
    }

    internal fun updateIds(
        context: Context,
        mgr: AppWidgetManager,
        ids: IntArray,
    ) {
        val state = DualRouteVpnService.uiState.value
        for (id in ids) {
            val prefs = DualRouteWidgetPrefs.load(context, id)
            val opts = mgr.getAppWidgetOptions(id)
            val minHeightDp = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 120)
            val views = buildRemoteViews(context, state, prefs, minHeightDp)
            mgr.updateAppWidget(id, views)
        }
    }

    private fun buildRemoteViews(
        context: Context,
        state: ServiceUiState,
        prefs: WidgetRowPrefs,
        minHeightDp: Int,
    ): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_dualroute)

        // Resolve visible rows according to user mode + actual widget height
        val isShort = minHeightDp in 1..115
        val showHeader: Boolean
        val showWifi: Boolean
        val showCell: Boolean
        val showProxy: Boolean
        when (prefs.mode) {
            WidgetLayoutMode.AUTO -> {
                showHeader = !isShort
                showWifi = true
                showCell = true
                showProxy = !isShort
            }
            WidgetLayoutMode.FULL_4 -> {
                showHeader = true
                showWifi = true
                showCell = true
                showProxy = true
            }
            WidgetLayoutMode.COMPACT_2 -> {
                showHeader = false
                showWifi = true
                showCell = true
                showProxy = false
            }
            WidgetLayoutMode.CUSTOM -> {
                val any = prefs.showHeader || prefs.showWifi || prefs.showCellular || prefs.showProxy
                showHeader = prefs.showHeader
                showWifi = if (any) prefs.showWifi else true
                showCell = if (any) prefs.showCellular else true
                showProxy = prefs.showProxy
            }
        }

        rv.setViewVisibility(R.id.widget_row_header, if (showHeader) View.VISIBLE else View.GONE)
        rv.setViewVisibility(R.id.widget_row_wifi, if (showWifi) View.VISIBLE else View.GONE)
        rv.setViewVisibility(R.id.widget_row_cell, if (showCell) View.VISIBLE else View.GONE)
        rv.setViewVisibility(R.id.widget_row_proxy, if (showProxy) View.VISIBLE else View.GONE)

        // Header status & Start/Stop button
        rv.setImageViewResource(
            R.id.widget_status_icon,
            if (state.running) R.drawable.ic_tile_dualroute_on else R.drawable.ic_tile_dualroute_off,
        )
        val headerTitle = if (state.running) {
            "双网路由 · 运行中 (${state.managedAppCount})"
        } else {
            "双网路由 · 已停止"
        }
        rv.setTextViewText(R.id.widget_title, headerTitle)
        rv.setTextViewText(R.id.widget_btn_toggle, if (state.running) "停止" else "启动")
        rv.setInt(
            R.id.widget_btn_toggle,
            "setBackgroundResource",
            if (state.running) R.drawable.widget_pill_stop else R.drawable.widget_pill_accent,
        )
        rv.setTextColor(
            R.id.widget_btn_toggle,
            context.getColor(
                if (state.running) R.color.widget_on_stop_container else R.color.widget_on_accent_container
            ),
        )

        // Wi-Fi row
        val wifi = state.networks.wifi
        val wifiTitle = when {
            !state.running -> "Wi-Fi · 待机"
            wifi.isReady -> buildString {
                append("Wi-Fi")
                if (wifi.wifiSsid.isNotBlank()) append(" · ").append(wifi.wifiSsid)
            }
            else -> "Wi-Fi · 未连接"
        }
        val wifiIpLine = when {
            !state.running -> "点击启动查看出口 IP"
            !wifi.isReady -> "无可用 Wi-Fi 连接"
            wifi.probingPublicIp -> "公网 IP 探测中..."
            wifi.publicIp.isNotBlank() && wifi.publicIp != "探测失败" -> buildString {
                append(wifi.publicIp)
                if (wifi.publicRegion.isNotBlank()) append(" · ").append(wifi.publicRegion)
            }
            wifi.localIpv4.isNotBlank() -> "本机 ${wifi.localIpv4}"
            else -> "已连接"
        }
        rv.setTextViewText(R.id.widget_wifi_title, wifiTitle)
        rv.setTextViewText(R.id.widget_wifi_ip, wifiIpLine)
        rv.setTextViewText(R.id.widget_wifi_bytes, formatCompactBytes(state.stats.wifiBytes))

        // Roaming / Cellular row
        val cell = state.networks.cellular
        val cellTitle = when {
            !state.running -> "漫游 / 数据 · 待机"
            cell.isReady -> buildString {
                append(if (cell.isRoaming) "漫游" else "移动数据")
                val carrier = cell.simCarrierName.ifBlank { cell.carrierName }
                if (carrier.isNotBlank()) {
                    append(" · ").append(carrier)
                    if (cell.simCountryIso.isNotBlank()) append(" ").append(cell.simCountryIso)
                }
            }
            else -> "移动数据 · 未连接"
        }
        val cellIpLine = when {
            !state.running -> "点击启动监控漫游出口与用量"
            !cell.isReady -> "蜂窝未激活"
            cell.probingPublicIp -> "公网 IP 探测中..."
            cell.publicIp.isNotBlank() && cell.publicIp != "探测失败" -> buildString {
                append(cell.publicIp)
                if (cell.publicRegion.isNotBlank()) append(" · ").append(cell.publicRegion)
            }
            cell.localIpv4.isNotBlank() -> "本机 ${cell.localIpv4}"
            else -> "已就绪"
        }
        rv.setTextViewText(R.id.widget_cell_title, cellTitle)
        rv.setTextViewText(R.id.widget_cell_ip, cellIpLine)
        rv.setTextViewText(R.id.widget_cell_bytes, formatCompactBytes(state.stats.cellularBytes))

        // Proxy row
        val proxySummary = state.widgetProxySummary
        rv.setTextViewText(R.id.widget_proxy_node, proxySummary.label)
        rv.setTextViewText(R.id.widget_proxy_latency, proxySummary.badge)

        // Click actions
        val openAppPi = PendingIntent.getActivity(
            context,
            3001,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        rv.setOnClickPendingIntent(R.id.widget_root, openAppPi)

        val togglePi = PendingIntent.getBroadcast(
            context,
            3002,
            Intent(context, DualRouteWidgetProvider::class.java).setAction(DualRouteWidgetProvider.ACTION_TOGGLE_VPN),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        rv.setOnClickPendingIntent(R.id.widget_btn_toggle, togglePi)

        val refreshPi = PendingIntent.getBroadcast(
            context,
            3003,
            Intent(context, DualRouteWidgetProvider::class.java).setAction(DualRouteWidgetProvider.ACTION_REFRESH),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        rv.setOnClickPendingIntent(R.id.widget_btn_refresh, refreshPi)

        return rv
    }

    private fun formatCompactBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format("%.2f GB", bytes / gb)
            bytes >= mb -> String.format("%.1f MB", bytes / mb)
            bytes >= kb -> String.format("%.0f KB", bytes / kb)
            else -> "$bytes B"
        }
    }
}
