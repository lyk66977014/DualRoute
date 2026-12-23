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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Per-job coroutine lifecycle registry so `onStopJob(params)` cancels ONLY the interrupted job
 * without poisoning the JobService instance's CoroutineScope for future rescheduled runs.
 */
internal class BootJobTaskRegistry(dispatcher: CoroutineDispatcher = Dispatchers.IO) {
    private val serviceScope = CoroutineScope(SupervisorJob() + dispatcher)
    private val activeJobs = ConcurrentHashMap<Int, Job>()

    fun launchJob(jobId: Int, block: suspend CoroutineScope.() -> Unit): Job {
        activeJobs.remove(jobId)?.cancel()
        val job = serviceScope.launch(block = block)
        activeJobs[jobId] = job
        job.invokeOnCompletion {
            activeJobs.remove(jobId, job)
        }
        return job
    }

    fun cancelJob(jobId: Int): Boolean {
        val job = activeJobs.remove(jobId) ?: return false
        job.cancel()
        return true
    }

    fun isActive(jobId: Int): Boolean = activeJobs[jobId]?.isActive == true

    fun destroy() {
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
        serviceScope.cancel()
    }
}

/**
 * Post-unlock delayed auto-start job scheduled by [BootReceiver].
 *
 * Uses [JobInfo.Builder.setMinimumLatency] so Android schedules the earliest attempt after
 * 15-30 seconds post-unlock (letting modem/roaming SIM, Wi-Fi, and hardware Keystore settle)
 * without blocking BroadcastReceiver's ANR budget.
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
            Log.i(TAG, "Scheduled earliest post-unlock auto-start in ${safeDelay}s (result=$res)")
        }

        fun cancel(context: Context) {
            runCatching {
                context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
            }
        }
    }

    private val tasks = BootJobTaskRegistry(Dispatchers.IO)

    override fun onStartJob(params: JobParameters?): Boolean {
        val jobId = params?.jobId ?: JOB_ID
        tasks.launchJob(jobId) {
            var needsReschedule = false
            try {
                val appCtx = applicationContext
                val um = appCtx.getSystemService(UserManager::class.java)
                if (um != null && !um.isUserUnlocked) {
                    Log.w(TAG, "User still locked when boot delay job fired; deferring")
                    needsReschedule = true
                    return@launchJob
                }
                val settings = PolicyStore(appCtx).currentSettings()
                if (!settings.autoStartOnBoot) {
                    Log.i(TAG, "Auto-start disabled before delay elapsed; skipping")
                    return@launchJob
                }
                if (DualRouteVpnService.uiState.value.running) {
                    Log.i(TAG, "DualRoute already running; skipping delayed boot start")
                    return@launchJob
                }
                if (VpnService.prepare(appCtx) != null) {
                    Log.w(TAG, "Skipping delayed boot auto-start: VPN permission not granted")
                    return@launchJob
                }
                Log.i(TAG, "Starting DualRouteVpnService after post-unlock delay (earliest ${settings.autoStartDelaySec}s)")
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
        val jobId = params?.jobId ?: JOB_ID
        tasks.cancelJob(jobId)
        // Do NOT cancel the entire JobService scope; allow subsequent runs on this instance.
        return false
    }

    override fun onDestroy() {
        tasks.destroy()
        super.onDestroy()
    }
}
