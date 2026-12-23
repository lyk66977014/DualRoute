package com.dualroute.app.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.UserManager
import android.util.Log
import com.dualroute.app.data.PolicyStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Schedules a post-unlock delayed auto-start of [DualRouteVpnService] via [BootDelayJobService]
 * when the user has explicitly enabled "autoStartOnBoot" and VPN consent has already been granted.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val appCtx = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val um = appCtx.getSystemService(UserManager::class.java)
                if (um != null && !um.isUserUnlocked) {
                    Log.w("DualRouteBoot", "Skipping $action: user not unlocked yet")
                    return@launch
                }
                val settings = PolicyStore(appCtx).currentSettings()
                if (!settings.autoStartOnBoot) return@launch
                if (VpnService.prepare(appCtx) != null) {
                    Log.w("DualRouteBoot", "Skipping auto-start: VPN permission not granted")
                    return@launch
                }
                Log.i(
                    "DualRouteBoot",
                    "Scheduling post-unlock DualRouteVpnService auto-start in ${settings.autoStartDelaySec}s after $action",
                )
                BootDelayJobService.schedule(appCtx, settings.autoStartDelaySec)
            } catch (e: Exception) {
                Log.w("DualRouteBoot", "Auto-start scheduling failed: ${e.message}")
            } finally {
                pending.finish()
            }
        }
    }
}
