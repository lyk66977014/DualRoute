package com.dualroute.app.model

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import com.dualroute.app.data.PolicyStore
import com.dualroute.app.model.AppNetworkPolicy.*
import com.dualroute.app.ui.forAppSave
import com.dualroute.app.ui.visibleBatchPatch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class SharedUidPatchTest {
    private class Prefs(initial: Preferences = emptyPreferences()) : DataStore<Preferences> {
        override val data = MutableStateFlow(initial)
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences) =
            transform(data.value).also { data.value = it }
    }

    private val orders = listOf(listOf("a", "b"), listOf("b", "a"))
    private val a = AppRoutingRule(CELLULAR_ONLY, OutboundRef(OutboundType.PROXY, listOf("one")),
        fallbackOnProxyFailure = false)
    private val b = a.copy(wifiOutbound = OutboundRef(OutboundType.PROXY, listOf("two")),
        fallbackOnProxyFailure = true)
    private val first = a.copy(policy = WIFI_FIRST)
    private val second = b.copy(policy = WIFI_FIRST)
    private val blocked = AppRoutingRule(BLOCK_ALL, fallbackOnProxyFailure = false)

    @Test fun singleBatchTemplateKeepEachDormantRuleAfterReload() = runBlocking {
        val draft = RoutingPolicyPatch.fromRule(a)
        assertEquals(draft, draft.forAppSave(false))
        for (names in orders) for (patch in listOf(draft.forAppSave(true), draft.visibleBatchPatch()!!,
            RoutingPolicyTemplate("id", "template", a).applicationPatch())) {
            val prefs = Prefs()
            val store = PolicyStore(prefs)
            store.setRule("a", a)
            store.setRule("b", b)
            store.applyRoutingPatch(setOf("b"), patch, names.associateWith { names })
            val file = File.createTempFile("rules", ".json")
            try {
                val key = stringPreferencesKey("policies_json")
                file.writeText(prefs.data.value[key]!!)
                val reopened = PolicyStore(Prefs(preferencesOf(key to file.readText())))
                assertEquals(mapOf("a" to a, "b" to b), reopened.currentSettings().rules)
            } finally {
                file.delete()
            }
        }
    }

    @Test fun conflictHasNoImplicitProxyOrFallback() {
        for (rules in listOf(listOf(first, second), listOf(second, first))) {
            val shared = sharedRule(rules)
            assertTrue(shared.conflict)
            assertEquals(blocked, shared.rule)
            assertEquals(blocked, shared.forMember(second))
        }
    }

    @Test fun commonViewKeepsOnlyUnanimousDormantFields() {
        val shared = sharedRule(listOf(a, b))
        assertFalse(shared.conflict)
        assertEquals(AppRoutingRule(CELLULAR_ONLY, fallbackOnProxyFailure = false), shared.rule)
        assertEquals(b, shared.forMember(b))
        assertEquals(a, shared.forMember(a))
        assertEquals(b, sharedRule(listOf(b, b)).rule)
        assertEquals(first, sharedRule(listOf(first, AppRoutingRule())).forMember(AppRoutingRule()))
    }

    @Test fun conflictingOrPausedAmbiguousRestoreRejectsWholeBatch() = runBlocking {
        for (names in orders) {
            val store = PolicyStore(Prefs())
            val peers = names.associateWith { names }
            store.setRule("a", first)
            store.setRule("b", second)
            for (policy in listOf(WIFI_FIRST, SYSTEM_DEFAULT)) {
                store.applyRoutingPatch(setOf("b"), RoutingPolicyPatch(policy = policy).takeIf {
                    policy == SYSTEM_DEFAULT
                } ?: RoutingPolicyPatch(), peers)
                val before = store.currentSettings().rules
                assertEquals(first.copy(policy = policy), before["a"])
                assertEquals(second.copy(policy = policy), before["b"])
                for (partial in listOf(RoutingPolicyPatch(WIFI_FIRST),
                    RoutingPolicyPatch(WIFI_FIRST, first.wifiOutbound, first.cellularOutbound))) {
                    val error = runCatching {
                        store.applyRoutingPatch(listOf("independent", "b"), partial, peers)
                    }.exceptionOrNull()
                    assertTrue(error is IllegalArgumentException)
                    assertEquals(before, store.currentSettings().rules)
                }
            }
            store.applyRoutingPatch(setOf("b"), RoutingPolicyPatch.fromRule(first).forAppSave(true), peers)
            assertEquals(mapOf("a" to first, "b" to first), store.currentSettings().rules)
        }
    }

    @Test fun explicitConflictResolutionKeepsInactiveFallback() = runBlocking {
        val store = PolicyStore(Prefs())
        store.setRule("a", first)
        store.setRule("b", second)
        val names = orders.first()
        store.applyRoutingPatch(names, RoutingPolicyPatch.fromRule(a).visibleBatchPatch()!!,
            names.associateWith { names })
        assertEquals(mapOf("a" to a, "b" to b), store.currentSettings().rules)
    }

    @Test fun freshMemberDoesNotInheritPausedProxy() = runBlocking {
        for (names in orders) {
            val store = PolicyStore(Prefs())
            store.setRule("a", a.copy(policy = SYSTEM_DEFAULT))
            store.applyRoutingPatch(setOf("b"), RoutingPolicyPatch(CELLULAR_ONLY),
                names.associateWith { names })
            assertEquals(AppRoutingRule(CELLULAR_ONLY), store.currentSettings().rules["b"])
            assertEquals(a, store.currentSettings().rules["a"])
        }
    }
}
