package com.dualroute.app.vpn

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.VpnService
import android.os.UserManager
import android.util.Log
import com.dualroute.app.data.PolicyStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Post-unlock delayed auto-start job scheduled by [BootReceiver].
 *
 * Waiting 15-30 seconds after device unlock lets the modem/roaming SIM, Wi-Fi, and hardware
 * Android Keystore (TEE) finish initializing before DualRoute starts its VPN engine and
 * decrypts proxy credentials, without blocking BroadcastReceiver's ANR budget.
 */
class BootDelayJobService : JobService() {

    companion object {
        private const val TAG = "DualRouteBootJob"
        const val JOB_ID = 8020

        fun schedule(context: Context, delaySec: Int) {
            val safeDelay = PolicyStore.sanitizeAutoStartDelaySec(delaySec)
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            val info = JobInfo.Builder(
                JOB_ID,
                ComponentName(context.applicationContext, BootDelayJobService::class.java),
            )
                .setMinimumLatency(safeDelay * 1000L)
                .setOverrideDeadline((safeDelay + 15) * 1000L)
                .setPersisted(false)
                .build()
            val res = scheduler.schedule(info)
            Log.i(TAG, "Scheduled delayed post-unlock auto-start in ${safeDelay}s (result=$res)")
        }

        fun cancel(context: Context) {
            runCatching {
                context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartJob(params: JobParameters?): Boolean {
        scope.launch {
            var needsReschedule = false
            try {
                val appCtx = applicationContext
                val um = appCtx.getSystemService(UserManager::class.java)
                if (um != null && !um.isUserUnlocked) {
                    Log.w(TAG, "User still locked when boot delay job fired; deferring")
                    needsReschedule = true
                    return@launch
                }
                val settings = PolicyStore(appCtx).currentSettings()
                if (!settings.autoStartOnBoot) {
                    Log.i(TAG, "Auto-start disabled before delay elapsed; skipping")
                    return@launch
                }
                if (DualRouteVpnService.uiState.value.running) {
                    Log.i(TAG, "DualRoute already running; skipping delayed boot start")
                    return@launch
                }
                if (VpnService.prepare(appCtx) != null) {
                    Log.w(TAG, "Skipping delayed boot auto-start: VPN permission not granted")
                    return@launch
                }
                Log.i(TAG, "Starting DualRouteVpnService after post-unlock delay (${settings.autoStartDelaySec}s)")
                DualRouteVpnService.start(appCtx)
            } catch (e: Exception) {
                Log.w(TAG, "Delayed boot auto-start failed: ${e.message}")
            } finally {
                jobFinished(params, needsReschedule)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        scope.cancel()
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
