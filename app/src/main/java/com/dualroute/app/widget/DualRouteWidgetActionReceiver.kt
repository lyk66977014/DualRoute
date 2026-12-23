package com.dualroute.app.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import com.dualroute.app.ui.MainActivity
import com.dualroute.app.vpn.DualRouteVpnService

/**
 * Non-exported receiver that handles home-screen widget button clicks delivered strictly via
 * app-created immutable PendingIntents. External apps cannot directly invoke these actions.
 */
class DualRouteWidgetActionReceiver : BroadcastReceiver() {

    companion object {
        internal const val ACTION_TOGGLE_VPN = "com.dualroute.app.widget.ACTION_TOGGLE_VPN"
        internal const val ACTION_REFRESH = "com.dualroute.app.widget.ACTION_REFRESH"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val appCtx = context.applicationContext
        when (action) {
            ACTION_TOGGLE_VPN -> {
                val running = DualRouteVpnService.uiState.value.running
                if (running) {
                    DualRouteVpnService.stop(appCtx)
                } else {
                    val consent = VpnService.prepare(appCtx)
                    if (consent == null) {
                        DualRouteVpnService.start(appCtx)
                    } else {
                        val launch = Intent(appCtx, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        appCtx.startActivity(launch)
                    }
                }
                DualRouteWidgetUpdater.requestUpdate(appCtx)
            }
            ACTION_REFRESH -> {
                if (DualRouteVpnService.uiState.value.running) {
                    DualRouteVpnService.probeExitIps(appCtx)
                }
                DualRouteWidgetUpdater.requestUpdate(appCtx)
            }
        }
    }
}
