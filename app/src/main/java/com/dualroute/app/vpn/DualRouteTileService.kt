package com.dualroute.app.vpn

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.dualroute.app.R
import com.dualroute.app.ui.MainActivity

class DualRouteTileService : TileService() {

    companion object {
        fun requestSync(context: Context) {
            runCatching {
                requestListeningState(context, ComponentName(context, DualRouteTileService::class.java))
            }
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        val running = DualRouteVpnService.uiState.value.running
        if (running) {
            DualRouteVpnService.stop(applicationContext)
        } else {
            val consent = VpnService.prepare(applicationContext)
            if (consent == null) {
                DualRouteVpnService.start(applicationContext)
            } else {
                val launch = Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val pi = PendingIntent.getActivity(
                        this, 2001, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    )
                    startActivityAndCollapse(pi)
                } else {
                    launchLegacy(launch)
                }
            }
        }
        syncTile()
    }

    // API 33 has no PendingIntent overload. Only the pre-34 branch calls this.
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun launchLegacy(intent: Intent) {
        if (Build.VERSION.SDK_INT < 34) startActivityAndCollapse(intent)
    }

    private fun syncTile() {
        val tile = qsTile ?: return
        val st = DualRouteVpnService.uiState.value
        tile.state = if (st.running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.icon = Icon.createWithResource(
            this,
            if (st.running) R.drawable.ic_tile_dualroute_on else R.drawable.ic_tile_dualroute_off,
        )
        tile.label = "双网路由"
        tile.subtitle = when {
            !st.running -> "已关闭"
            st.managedAppCount > 0 -> "已托管 ${st.managedAppCount} 应用"
            else -> "待机中"
        }
        tile.updateTile()
    }
}
