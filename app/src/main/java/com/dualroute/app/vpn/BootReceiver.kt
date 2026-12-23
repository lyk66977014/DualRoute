package com.dualroute.app.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.util.Log
import com.dualroute.app.data.PolicyStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Restores DualRouteVpnService on device boot when the user has explicitly enabled
 * "autoStartOnBoot" and VPN consent has already been granted.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val settings = PolicyStore(context.applicationContext).currentSettings()
                if (!settings.autoStartOnBoot) return@launch
                if (VpnService.prepare(context.applicationContext) != null) {
                    Log.w("DualRouteBoot", "Skipping auto-start: VPN permission not granted")
                    return@launch
                }
                Log.i("DualRouteBoot", "Auto-starting DualRouteVpnService after $action")
                DualRouteVpnService.start(context.applicationContext)
            } catch (e: Exception) {
                Log.w("DualRouteBoot", "Auto-start failed: ${e.message}")
            } finally {
                pending.finish()
            }
        }
    }
}
