package com.dualroute.app.data

import android.app.Application
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Local only. Never travels with the portable policy backup. */
class DualRouteApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val prefs = getSharedPreferences("device_access", MODE_PRIVATE)
        ConfigLock.initialize(prefs.getBoolean("locked", false)) { value ->
            // Publish the change only after the device preference is durable.
            // KTX edit(commit = true) discards the result needed by EditGate.
            val saved = prefs.edit().putBoolean("locked", value).commit()
            saved
        }
    }
}

internal class EditGate {
    private val state = MutableStateFlow(false)
    val locked = state.asStateFlow()
    private var writers = 0
    private var persist: (Boolean) -> Boolean = { true }

    @Synchronized fun initialize(initial: Boolean, save: (Boolean) -> Boolean) {
        state.value = initial
        persist = save
    }

    // Never block the main thread waiting for a catalog transaction or split it in two.
    @Synchronized fun change(expected: Boolean, next: Boolean): Boolean {
        if (state.value != expected || writers != 0 || !persist(next)) return false
        state.value = next
        return true
    }

    suspend fun <T> editing(block: suspend () -> T): T {
        synchronized(this) {
            if (state.value) throw CancellationException("配置已锁定")
            writers++
        }
        return try { block() } finally { synchronized(this) { writers-- } }
    }
}

internal val ConfigLock = EditGate()
