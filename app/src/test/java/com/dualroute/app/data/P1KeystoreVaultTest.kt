package com.dualroute.app.data

import com.dualroute.app.model.OutboundRef
import com.dualroute.app.model.OutboundType
import com.dualroute.app.model.ProxyGroupConfig
import com.dualroute.app.model.ProxyGroupMode
import com.dualroute.app.model.ProxyNodeConfig
import com.dualroute.app.model.ProxyProtocol
import com.dualroute.app.model.SubscriptionConfig
import com.dualroute.app.model.expandOutboundRef
import com.google.crypto.tink.Aead
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException

class P1KeystoreVaultTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    /** Simple deterministic test AEAD using XOR + header + AAD tag check so corruption fails cleanly. */
    private class FakeAead(private val keyByte: Byte = 0x5A) : Aead {
        override fun encrypt(plaintext: ByteArray, associatedData: ByteArray?): ByteArray {
            val aadTag = (associatedData?.fold(0) { acc, b -> acc xor (b.toInt() and 0xFF) } ?: 0).toByte()
            val out = ByteArray(plaintext.size + 3)
            out[0] = 0x44 // 'D'
            out[1] = 0x52 // 'R'
            out[2] = aadTag
            for (i in plaintext.indices) {
                out[i + 3] = (plaintext[i].toInt() xor keyByte.toInt()).toByte()
            }
            return out
        }

        override fun decrypt(ciphertext: ByteArray, associatedData: ByteArray?): ByteArray {
            if (ciphertext.size < 3 || ciphertext[0] != 0x44.toByte() || ciphertext[1] != 0x52.toByte()) {
                throw GeneralSecurityException("invalid ciphertext header")
            }
            val expectedTag = (associatedData?.fold(0) { acc, b -> acc xor (b.toInt() and 0xFF) } ?: 0).toByte()
            if (ciphertext[2] != expectedTag) {
                throw GeneralSecurityException("AAD mismatch")
            }
            val out = ByteArray(ciphertext.size - 3)
            for (i in out.indices) {
                out[i] = (ciphertext[i + 3].toInt() xor keyByte.toInt()).toByte()
            }
            return out
        }
    }

    private class ControllableBackend(
        var aead: Aead = FakeAead(),
        var keyUnavailable: Boolean = false,
    ) : VaultCryptoBackend {
        var resetCount = 0

        override fun getAead(hasExistingCiphertext: Boolean): Aead {
            if (keyUnavailable) {
                throw ProxyStoreLockedException(
                    EncryptedStoreStatus.KEY_UNAVAILABLE,
                    "simulated Keystore unavailable",
                )
            }
            return aead
        }

        override fun resetCache() {
            resetCount++
        }
    }

    private fun sampleNode(id: String = "n1") = ProxyNodeConfig(
        id = id,
        name = "HK Node",
        protocol = ProxyProtocol.SOCKS5,
        host = "hk.example.com",
        port = 1080,
        subscriptionId = "sub1",
    )

    private fun sampleSub(id: String = "sub1") = SubscriptionConfig(
        id = id,
        name = "TestSub",
        url = "https://example.com/sub",
    )

    private fun sampleGroup(id: String = "g1") = ProxyGroupConfig(
        id = id,
        name = "HK Group",
        mode = ProxyGroupMode.MANUAL,
        useManualNodes = true,
        nodeIds = listOf("n1"),
    )

    @Test
    fun idleCacheReleasePreservesEncryptedCatalogAndAppliedSnapshot() = runBlocking {
        val store = ProxyNodeStore(tempDir.newFolder("idle"), ControllableBackend(), ProxyNodeStore.StoreRuntimeState(),
            onLogWarn = {}, onLogError = {})
        store.saveNode(sampleNode())
        store.saveGroup(sampleGroup())
        store.saveSubscription(sampleSub())
        val snapshot = store.currentNodes()
        val revision = store.catalogRevision
        store.releaseIdleCatalog()
        assertTrue(store.nodesFlow.value.isEmpty())
        assertTrue(store.groupsFlow.value.isEmpty())
        assertTrue(store.subscriptionsFlow.value.isEmpty())
        assertEquals(revision, store.catalogRevision)
        assertEquals(listOf(sampleNode()), snapshot)
        assertEquals(snapshot, store.currentNodes())
        assertEquals(listOf(sampleGroup()), store.currentGroups())
        assertEquals(listOf(sampleSub()), store.currentSubscriptions())
    }

    @Test
    fun keyUnavailable_preservesExistingFiles_blocksWrites_failsClosed_andRecoversOnRetry() = runBlocking {
        val dir = tempDir.newFolder("vault_key_unavail")
        val backend = ControllableBackend()

        // 1) Initial write of all 3 encrypted stores (nodes, subscriptions, groups)
        val writer = ProxyNodeStore(dir, backend, ProxyNodeStore.StoreRuntimeState(), onLogWarn = {}, onLogError = {})
        assertEquals(EncryptedStoreStatus.EMPTY, writer.storeHealthFlow.value.status)
        writer.saveNode(sampleNode())
        writer.saveSubscription(sampleSub())
        writer.saveGroup(sampleGroup())
        assertEquals(EncryptedStoreStatus.READY, writer.storeHealthFlow.value.status)

        val origNodesBytes = File(dir, ProxyNodeStore.STORE_FILE_NAME).readBytes()
        val origSubsBytes = File(dir, ProxyNodeStore.SUBS_FILE_NAME).readBytes()
        val origGroupsBytes = File(dir, ProxyNodeStore.GROUPS_FILE_NAME).readBytes()

        // 2) Simulate restart with Keystore temporarily unavailable
        backend.keyUnavailable = true
        val lockedStore = ProxyNodeStore(dir, backend, ProxyNodeStore.StoreRuntimeState(), onLogWarn = {}, onLogError = {})
        val nodesWhileLocked = lockedStore.currentNodes()
        val subsWhileLocked = lockedStore.currentSubscriptions()
        val groupsWhileLocked = lockedStore.currentGroups()

        assertTrue(nodesWhileLocked.isEmpty())
        assertTrue(subsWhileLocked.isEmpty())
        assertTrue(groupsWhileLocked.isEmpty())
        assertEquals(EncryptedStoreStatus.KEY_UNAVAILABLE, lockedStore.storeHealthFlow.value.status)
        assertTrue(lockedStore.storeHealthFlow.value.isLocked)

        // Verify P1 #1 interaction: existing proxy binding expands to PROXY with empty candidates (fail-closed!)
        val expanded = expandOutboundRef(
            ref = OutboundRef(OutboundType.PROXY, listOf("n1")),
            nodes = nodesWhileLocked,
            groups = groupsWhileLocked,
        )
        assertEquals(OutboundType.PROXY, expanded.type)
        assertTrue(expanded.nodeIds.isEmpty())

        // Verify ALL mutations are blocked and NEVER overwrite the existing ciphertext files
        assertLockedThrows { lockedStore.saveNode(sampleNode("n2")) }
        assertLockedThrows { lockedStore.replaceSubscriptionNodes(sampleSub(), listOf(sampleNode("n2"))) }
        assertLockedThrows { lockedStore.saveGroup(sampleGroup("g2")) }

        assertArrayEquals(origNodesBytes, File(dir, ProxyNodeStore.STORE_FILE_NAME).readBytes())
        assertArrayEquals(origSubsBytes, File(dir, ProxyNodeStore.SUBS_FILE_NAME).readBytes())
        assertArrayEquals(origGroupsBytes, File(dir, ProxyNodeStore.GROUPS_FILE_NAME).readBytes())

        // 3) Keystore becomes available again -> retryUnlock restores ALL 3 stores intact!
        backend.keyUnavailable = false
        val retryRes = lockedStore.retryUnlock()
        assertTrue(retryRes.isSuccess)
        assertEquals(EncryptedStoreStatus.READY, lockedStore.storeHealthFlow.value.status)
        assertFalse(lockedStore.storeHealthFlow.value.isLocked)
        assertEquals(1, lockedStore.currentNodes().size)
        assertEquals("n1", lockedStore.currentNodes().first().id)
        assertEquals(1, lockedStore.currentSubscriptions().size)
        assertEquals(1, lockedStore.currentGroups().size)
    }

    @Test
    fun ciphertextUnreadable_preservesAllThreeStoreFilesAndBlocksOverwrite() = runBlocking {
        val dir = tempDir.newFolder("vault_corrupt")
        val backend = ControllableBackend()
        val store1 = ProxyNodeStore(dir, backend, ProxyNodeStore.StoreRuntimeState(), onLogWarn = {}, onLogError = {})
        store1.saveNode(sampleNode())
        store1.saveSubscription(sampleSub())
        store1.saveGroup(sampleGroup())

        val origSubsBytes = File(dir, ProxyNodeStore.SUBS_FILE_NAME).readBytes()
        val origGroupsBytes = File(dir, ProxyNodeStore.GROUPS_FILE_NAME).readBytes()

        // Corrupt primary nodes ciphertext (no .bak exists yet after single write)
        val corruptBytes = byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x04)
        val nodesFile = File(dir, ProxyNodeStore.STORE_FILE_NAME)
        nodesFile.writeBytes(corruptBytes)

        val store2 = ProxyNodeStore(dir, backend, ProxyNodeStore.StoreRuntimeState(), onLogWarn = {}, onLogError = {})
        assertTrue(store2.currentNodes().isEmpty())
        assertEquals(EncryptedStoreStatus.CIPHERTEXT_UNREADABLE, store2.storeHealthFlow.value.status)
        assertTrue(store2.storeHealthFlow.value.isLocked)

        // Verify P1 #1 fail-closed: bound proxy node or group stays PROXY with empty candidates
        val expanded = expandOutboundRef(
            ref = OutboundRef(OutboundType.PROXY, listOf("n1")),
            nodes = store2.currentNodes(),
            groups = store2.currentGroups(),
        )
        assertEquals(OutboundType.PROXY, expanded.type)
        assertTrue(expanded.nodeIds.isEmpty())

        // All mutating paths must be blocked across nodes, subscriptions, and groups
        assertLockedThrows { store2.saveNode(sampleNode("n9")) }
        assertLockedThrows { store2.saveSubscription(sampleSub("sub9")) }
        assertLockedThrows { store2.replaceSubscriptionNodes(sampleSub(), listOf(sampleNode("n9"))) }
        assertLockedThrows { store2.saveGroup(sampleGroup("g9")) }

        // Corrupt nodes file AND valid subs/groups files must all remain preserved untouched
        assertArrayEquals(corruptBytes, nodesFile.readBytes())
        assertArrayEquals(origSubsBytes, File(dir, ProxyNodeStore.SUBS_FILE_NAME).readBytes())
        assertArrayEquals(origGroupsBytes, File(dir, ProxyNodeStore.GROUPS_FILE_NAME).readBytes())
    }

    @Test
    fun writeInterruption_preservesLastIntactVersionAcrossAllStoresAndRecoversFromBackup() = runBlocking {
        val dir = tempDir.newFolder("vault_atomic")
        val backend = ControllableBackend()
        var failNextReplace = false

        val store = ProxyNodeStore(
            baseDir = dir,
            cryptoBackend = backend,
            sharedState = ProxyNodeStore.StoreRuntimeState(),
            atomicReplace = { src, dst ->
                if (failNextReplace) {
                    throw IOException("simulated power loss during rename of ${dst.name}")
                }
                defaultAtomicFileReplace(src, dst)
            },
            onLogWarn = {},
            onLogError = {},
        )

        // Write v1 cleanly across nodes, subscriptions, and groups
        store.saveNode(sampleNode("v1"))
        store.saveSubscription(sampleSub("sub_v1"))
        store.saveGroup(sampleGroup("grp_v1"))
        val v1NodesBytes = File(dir, ProxyNodeStore.STORE_FILE_NAME).readBytes()
        val v1SubsBytes = File(dir, ProxyNodeStore.SUBS_FILE_NAME).readBytes()
        val v1GroupsBytes = File(dir, ProxyNodeStore.GROUPS_FILE_NAME).readBytes()

        // Interrupt writes across all three stores -> v1 files stay intact!
        failNextReplace = true
        try { store.saveNode(sampleNode("v2")); fail("expected IOException") } catch (_: IOException) {}
        try { store.saveSubscription(sampleSub("sub_v2")); fail("expected IOException") } catch (_: IOException) {}
        try { store.saveGroup(sampleGroup("grp_v2")); fail("expected IOException") } catch (_: IOException) {}
        assertArrayEquals(v1NodesBytes, File(dir, ProxyNodeStore.STORE_FILE_NAME).readBytes())
        assertArrayEquals(v1SubsBytes, File(dir, ProxyNodeStore.SUBS_FILE_NAME).readBytes())
        assertArrayEquals(v1GroupsBytes, File(dir, ProxyNodeStore.GROUPS_FILE_NAME).readBytes())

        // Complete v2 write cleanly so `.bak` holds v1 and primary holds v1+v2,
        // then simulate primary truncation (0 bytes) -> reload automatically recovers from `.bak`!
        failNextReplace = false
        store.saveNode(sampleNode("v2"))
        assertTrue(File(dir, "${ProxyNodeStore.STORE_FILE_NAME}.bak").exists())

        File(dir, ProxyNodeStore.STORE_FILE_NAME).writeBytes(ByteArray(0))
        val recoveredStore = ProxyNodeStore(dir, backend, ProxyNodeStore.StoreRuntimeState(), onLogWarn = {}, onLogError = {})
        val recovered = recoveredStore.currentNodes()
        assertEquals(1, recovered.size)
        assertEquals("v1", recovered.first().id)
        assertEquals(EncryptedStoreStatus.READY, recoveredStore.storeHealthFlow.value.status)
    }

    @Test
    fun corruptPrimary_validBackup_repairFails_preservesOnlyValidBakAcrossAllThreeStores() = runBlocking {
        val dir = tempDir.newFolder("vault_bak_guard")
        val backend = ControllableBackend()
        var failAllAtomicMoves = false

        fun newStore() = ProxyNodeStore(
            baseDir = dir,
            cryptoBackend = backend,
            sharedState = ProxyNodeStore.StoreRuntimeState(),
            atomicReplace = { src, dst ->
                if (failAllAtomicMoves) {
                    throw IOException("simulated disk write failure on ${dst.name}")
                }
                defaultAtomicFileReplace(src, dst)
            },
            onLogWarn = {},
            onLogError = {},
        )

        // 1) Write v1 then v2 across ALL THREE stores so `.bak` holds valid v1 and primary holds v1+v2.
        val initStore = newStore()
        initStore.saveNode(sampleNode("n_v1"))
        initStore.saveNode(sampleNode("n_v2"))
        initStore.saveSubscription(sampleSub("s_v1"))
        initStore.saveSubscription(sampleSub("s_v2"))
        initStore.saveGroup(sampleGroup("g_v1"))
        initStore.saveGroup(sampleGroup("g_v2"))

        val nodesBak = File(dir, "${ProxyNodeStore.STORE_FILE_NAME}.bak")
        val subsBak = File(dir, "${ProxyNodeStore.SUBS_FILE_NAME}.bak")
        val groupsBak = File(dir, "${ProxyNodeStore.GROUPS_FILE_NAME}.bak")
        val origNodesBakBytes = nodesBak.readBytes()
        val origSubsBakBytes = subsBak.readBytes()
        val origGroupsBakBytes = groupsBak.readBytes()

        // 2) Corrupt all three primary files (non-empty garbage) AND inject disk failure on repair move.
        val corruptBytes = "CORRUPT_PRIMARY_DATA".toByteArray()
        File(dir, ProxyNodeStore.STORE_FILE_NAME).writeBytes(corruptBytes)
        File(dir, ProxyNodeStore.SUBS_FILE_NAME).writeBytes(corruptBytes)
        File(dir, ProxyNodeStore.GROUPS_FILE_NAME).writeBytes(corruptBytes)
        failAllAtomicMoves = true

        // 3) Reload: `.bak` decrypts cleanly, repair fails -> enters BACKUP_READ_ONLY (write-locked)!
        val readOnlyStore = newStore()
        assertEquals(listOf("n_v1"), readOnlyStore.currentNodes().map { it.id })
        assertEquals(listOf("s_v1"), readOnlyStore.currentSubscriptions().map { it.id })
        assertEquals(listOf("g_v1"), readOnlyStore.currentGroups().map { it.id })
        assertEquals(EncryptedStoreStatus.BACKUP_READ_ONLY, readOnlyStore.storeHealthFlow.value.status)
        assertTrue(readOnlyStore.storeHealthFlow.value.isLocked)

        // 4) Subsequent save attempts MUST be blocked and NEVER overwrite the only valid `.bak`!
        assertLockedThrows { readOnlyStore.saveNode(sampleNode("n_v3")) }
        assertLockedThrows { readOnlyStore.saveSubscription(sampleSub("s_v3")) }
        assertLockedThrows { readOnlyStore.saveGroup(sampleGroup("g_v3")) }
        assertArrayEquals(origNodesBakBytes, nodesBak.readBytes())
        assertArrayEquals(origSubsBakBytes, subsBak.readBytes())
        assertArrayEquals(origGroupsBakBytes, groupsBak.readBytes())

        // 5) Once disk fault clears, retryUnlock repairs all three primaries and restores READY state.
        failAllAtomicMoves = false
        val retryRes = readOnlyStore.retryUnlock()
        assertTrue(retryRes.isSuccess)
        assertEquals(EncryptedStoreStatus.READY, readOnlyStore.storeHealthFlow.value.status)
        assertFalse(readOnlyStore.storeHealthFlow.value.isLocked)

        // Subsequent writes now succeed cleanly!
        readOnlyStore.saveNode(sampleNode("n_v3"))
        assertEquals(listOf("n_v1", "n_v3"), readOnlyStore.currentNodes().map { it.id })
    }

    @Test
    fun legacyLocalCiphertextCompatibility_decryptsExistingCiphertextCleanly() = runBlocking {
        val dir = tempDir.newFolder("vault_legacy")
        val legacyAead = FakeAead(keyByte = 0x33)
        val legacyBackend = ControllableBackend(aead = legacyAead)

        val legacyWriter = ProxyNodeStore(dir, legacyBackend, ProxyNodeStore.StoreRuntimeState(), onLogWarn = {}, onLogError = {})
        legacyWriter.saveNode(sampleNode("legacy_n1"))
        legacyWriter.saveSubscription(sampleSub("legacy_s1"))
        legacyWriter.saveGroup(sampleGroup("legacy_g1"))

        // Reopen with same legacy local keyset material -> must read all three stores cleanly without re-keying.
        val reader = ProxyNodeStore(dir, legacyBackend, ProxyNodeStore.StoreRuntimeState(), onLogWarn = {}, onLogError = {})
        assertEquals(listOf("legacy_n1"), reader.currentNodes().map { it.id })
        assertEquals(listOf("legacy_s1"), reader.currentSubscriptions().map { it.id })
        assertEquals(listOf("legacy_g1"), reader.currentGroups().map { it.id })
        assertEquals(EncryptedStoreStatus.READY, reader.storeHealthFlow.value.status)
    }

    private suspend fun assertLockedThrows(block: suspend () -> Unit) {
        try {
            block()
            fail("expected ProxyStoreLockedException")
        } catch (_: ProxyStoreLockedException) {
            // expected
        }
    }
    private fun prefs(afterWrite: () -> Unit = {}): PolicyStore {
        val memory = object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> {
            override val data = kotlinx.coroutines.flow.MutableStateFlow(androidx.datastore.preferences.core.emptyPreferences())
            override suspend fun updateData(transform: suspend (androidx.datastore.preferences.core.Preferences) ->
                androidx.datastore.preferences.core.Preferences) = transform(data.value).also { data.value = it; afterWrite() }
        }
        return PolicyStore(memory)
    }

    @Test fun configLockProtectsCatalogRulesSettingsAndBackup() = runBlocking {
        val policy = prefs()
        val store = ProxyNodeStore(tempDir.newFolder(), ControllableBackend(), ProxyNodeStore.StoreRuntimeState(),
            policies = policy, onLogWarn = {}, onLogError = {})
        store.saveNode(sampleNode())
        val before = store.currentNodes()
        val oldSettings = policy.currentSettings()
        val pass = "local fixture".toCharArray()
        val backup = store.exportPortable(pass)
        suspend fun blocked(action: suspend () -> Unit) {
            val error = runCatching { action() }.exceptionOrNull()
            assertTrue(error is kotlinx.coroutines.CancellationException)
        }
        assertTrue(ConfigLock.change(false, true))
        try {
            blocked { policy.setProxyIpv6Enabled(true) }
            blocked { policy.setLanBypassEnabled(false) }
            blocked { policy.resetAllPolicies() }
            blocked { policy.setPolicy("app", com.dualroute.app.model.AppNetworkPolicy.WIFI_ONLY) }
            blocked { policy.saveRoutingTemplate(null, "test", com.dualroute.app.model.AppRoutingRule()) }
            blocked { store.saveSubscription(sampleSub()) }
            blocked { store.saveGroup(sampleGroup()) }
            blocked { store.deleteNode(before.single().id) }
            blocked { store.addNodesBatch(listOf(sampleNode("n2"))) }
            blocked { store.exportPortable(pass) }
            blocked { store.restorePortable(backup, pass) }
            assertEquals(oldSettings, policy.currentSettings())
            assertEquals(before, store.currentNodes())
        } finally {
            assertTrue(ConfigLock.change(true, false))
        }
        policy.setProxyIpv6Enabled(true)
        assertTrue(policy.currentSettings().proxyIpv6Enabled)
    }

    @Test fun cannotLockDuringTransactionOrBypassFailedPersistence() = runBlocking {
        val gate = EditGate()
        gate.editing { assertFalse(gate.change(false, true)) }
        assertTrue(gate.change(false, true))
        gate.initialize(true) { false }
        assertFalse(gate.change(true, false))
        assertTrue(gate.locked.value)
    }

    @Test
    fun portableRestorePreservesIdentitiesAcrossDifferentLocalKeys() = runBlocking {
        val src = prefs()
        val dst = prefs()
        val a = ProxyNodeStore(tempDir.newFolder(), ControllableBackend(), ProxyNodeStore.StoreRuntimeState(),
            policies = src, onLogWarn = {}, onLogError = {})
        val folder = tempDir.newFolder()
        fun target() = ProxyNodeStore(folder, ControllableBackend(FakeAead(42)), ProxyNodeStore.StoreRuntimeState(),
            policies = dst, onLogWarn = {}, onLogError = {})
        val group = sampleGroup().copy(nodeIds = listOf("n2","n1"))
        a.saveNode(sampleNode().copy(password = "dummy-pass"))
        a.saveNode(sampleNode("n2"))
        a.saveGroup(group)
        a.saveSubscription(sampleSub())
        val rule = com.dualroute.app.model.AppRoutingRule(com.dualroute.app.model.AppNetworkPolicy.WIFI_FIRST,
            OutboundRef(OutboundType.PROXY, listOf(group.refId)), OutboundRef(OutboundType.PROXY, listOf("n1")), false)
        src.setRule("example.app", rule)
        src.saveRoutingTemplate(null, "example", rule)
        val pass = "local fixture".toCharArray()
        val file = a.exportPortable(pass)
        assertFalse(String(file).contains("dummy-pass"))
        val b = target()
        b.saveNode(sampleNode("old"))
        assertTrue(runCatching { b.restorePortable(file, "incorrect".toCharArray()) }.isFailure)
        val broken = file.clone()
        broken[broken.lastIndex] = (broken.last().toInt() xor 1).toByte()
        assertTrue(runCatching { b.restorePortable(broken, pass) }.isFailure)
        assertEquals("old", target().currentNodes().single().id)
        assertEquals(0, b.restorePortable(file, pass).unresolvedCount)
        assertEquals(a.currentNodes(), target().currentNodes())
        assertEquals(a.currentGroups(), target().currentGroups())
        assertEquals(a.currentSubscriptions(), target().currentSubscriptions())
        assertEquals(src.currentSettings(), dst.currentSettings())
        assertEquals(rule, dst.currentSettings().rules["example.app"])
        val direct = a.exportPortable()
        assertFalse(PortableBackup.isEncrypted(direct))
        assertTrue(PortableBackup.isEncrypted(file))
        val damaged = direct.clone()
        damaged[damaged.lastIndex] = (damaged.last().toInt() xor 1).toByte()
        b.saveNode(sampleNode("before"))
        assertTrue(runCatching { b.restorePortable(damaged) }.isFailure)
        assertTrue(target().currentNodes().any { it.id == "before" })
        assertEquals(0, b.restorePortable(direct).unresolvedCount)
        assertEquals(a.currentNodes(), target().currentNodes())
        assertEquals(a.currentGroups(), target().currentGroups())
        assertEquals(a.currentSubscriptions(), target().currentSubscriptions())
        assertEquals(src.currentSettings(), dst.currentSettings())
    }

    @Test fun backupName() {
        assertEquals("DualRoute_v0.8.8-beta_20261225_153025.drbackup",
            PortableBackup.filename("0.8.8-beta", java.time.LocalDateTime.of(2026,12,25,15,30,25)))
    }

    @Test
    fun staleRefreshAndReorderedAccounts() = runBlocking {
        val a = ProxyNodeStore(tempDir.newFolder(), ControllableBackend(), ProxyNodeStore.StoreRuntimeState(),
            onLogWarn = {}, onLogError = {})
        val sub = sampleSub()
        a.saveSubscription(sub)
        val first = sampleNode().copy(username = "a")
        val second = sampleNode("n2").copy(username = "b")
        a.saveNode(first)
        a.saveNode(second)
        val past = a.beginRefresh(sub)
        val ticket = a.beginRefresh(sub)
        val incoming = listOf(second.copy(id = "x"), first.copy(id = "y"))
        assertTrue(runCatching { a.replaceSubscriptionNodes(sub, incoming, past) }.isFailure)
        a.replaceSubscriptionNodes(sub, incoming, ticket)
        assertEquals(listOf(second, first), a.currentNodes())
        val current = a.currentSubscriptions().single()
        val stale = a.beginRefresh(current)
        a.saveSubscription(current.copy(name = "edited"))
        assertTrue(runCatching { a.replaceSubscriptionNodes(current, incoming, stale) }.isFailure)
        a.deleteSubscription(sub.id)
        assertTrue(runCatching { a.replaceSubscriptionNodes(current, incoming, stale) }.isFailure)
        assertTrue(a.currentSubscriptions().isEmpty())
    }

    @Test
    fun failedRefreshRestoresAllFilesAndInterruptedJournalReplays() = runBlocking {
        val dir = tempDir.newFolder()
        var fail = false
        fun store() = ProxyNodeStore(dir, ControllableBackend(), ProxyNodeStore.StoreRuntimeState(),
            atomicReplace = { from, to ->
                if (fail && to.name == ProxyNodeStore.SUBS_FILE_NAME) throw IOException("fault")
                defaultAtomicFileReplace(from, to)
            }, onLogWarn = {}, onLogError = {})
        val a = store()
        a.saveSubscription(sampleSub())
        a.saveGroup(sampleGroup())
        a.saveNode(sampleNode())
        fail = true
        assertTrue(runCatching { a.replaceSubscriptionNodes(sampleSub(), listOf(sampleNode("new").copy(password="b"))) }.isFailure)
        assertEquals(listOf(sampleNode()), store().currentNodes())
        assertEquals(listOf(sampleGroup()), store().currentGroups())
        assertEquals(listOf(sampleSub()), store().currentSubscriptions())
        val file = File(dir, ProxyNodeStore.STORE_FILE_NAME)
        val journal = CatalogJournal(dir, listOf(file))
        journal.begin()
        file.writeText("partial")
        journal.recover(null)
        assertEquals(listOf(sampleNode()), store().currentNodes())
    }
    @Test
    fun invalidLegacyBackupNeverReplacesRulesOrCatalog() = runBlocking {
        val p = prefs()
        val a = ProxyNodeStore(tempDir.newFolder(), ControllableBackend(), ProxyNodeStore.StoreRuntimeState(),
            policies = p, onLogWarn = {}, onLogError = {})
        val rule = com.dualroute.app.model.AppRoutingRule(com.dualroute.app.model.AppNetworkPolicy.WIFI_FIRST,
            OutboundRef(OutboundType.PROXY, listOf("n1")))
        p.setRule("fixture.app", rule)
        p.saveRoutingTemplate(null, "demo", rule)
        a.saveNode(sampleNode())
        val initial = p.currentSettings()
        val json = p.exportBackupJson()
        val bad = org.json.JSONObject(json)
        bad.getJSONArray("routingTemplates").getJSONObject(0).getJSONObject("rule").getJSONObject("wifiOutbound").put("type","bad")
        for (invalid in listOf(bad.toString(), """{"policies":{"fixture.app":99999}}""",
            """{"rules":{"fixture.app":99}}""", """{"rules":{"fixture.app":{"policy":true}}}""",
            """{"rules":{},"proxyGroups":[{"id":"a"},{"id":"a"}]}""",
            """{"schemaVersion":7,"rules":{"fixture.app":{"policy":1}}}""")) {
            assertTrue(runCatching { a.restoreLegacy(invalid) }.isFailure)
            assertEquals(initial, p.currentSettings())
            assertEquals(listOf(sampleNode()), a.currentNodes())
        }
        a.restoreLegacy(json)
        assertEquals(initial, p.currentSettings())
        a.restoreLegacy("""{"policies":{"fixture.app":${rule.policy.code}}}""")
        assertEquals(rule.policy, p.currentSettings().rules.getValue("fixture.app").policy)
    }

    @Test
    fun editingOrDeletingChildInvalidatesOnlyItsSubscription() = runBlocking {
        val a = ProxyNodeStore(tempDir.newFolder(), ControllableBackend(), ProxyNodeStore.StoreRuntimeState(),
            onLogWarn = {}, onLogError = {})
        val sub = sampleSub()
        val other = sampleSub("sub2")
        a.saveNode(sampleNode())
        a.saveSubscription(sub)
        a.saveSubscription(other)
        val first = a.beginRefresh(sub)
        val unrelated = a.beginRefresh(other)
        val edit = sampleNode().copy(name = "user edit")
        a.saveNode(edit)
        assertTrue(runCatching { a.replaceSubscriptionNodes(sub, listOf(sampleNode()), first) }.isFailure)
        assertEquals(edit, a.currentNodes().single())
        val next = a.beginRefresh(sub)
        a.deleteNode(edit.id)
        assertTrue(runCatching { a.replaceSubscriptionNodes(sub, listOf(sampleNode()), next) }.isFailure)
        val second = sampleNode("n2").copy(subscriptionId = other.id)
        a.replaceSubscriptionNodes(other, listOf(second), unrelated)
        assertEquals(listOf(second), a.currentNodes())
    }

    @Test
    fun manualDeletesClearTemplateAndRuleTogetherWithoutDowngrade() = runBlocking {
        val p = prefs()
        val folder = tempDir.newFolder()
        var failWrite = false
        fun store() = ProxyNodeStore(folder, ControllableBackend(), ProxyNodeStore.StoreRuntimeState(),
            atomicReplace = { src, dst ->
                if (failWrite && dst.name == ProxyNodeStore.GROUPS_FILE_NAME) throw IOException("test")
                defaultAtomicFileReplace(src, dst)
            }, policies = p, onLogWarn = {}, onLogError = {})
        val a = store()
        a.saveNode(sampleNode())
        a.saveGroup(sampleGroup())
        val rule = com.dualroute.app.model.AppRoutingRule(com.dualroute.app.model.AppNetworkPolicy.WIFI_FIRST,
            OutboundRef(OutboundType.PROXY, listOf("n1")), OutboundRef(OutboundType.PROXY,listOf(sampleGroup().refId)))
        p.setRule("fixture.app",rule)
        p.saveRoutingTemplate(null,"fixture",rule)
        failWrite = true
        assertTrue(runCatching { a.deleteNode("n1") }.isFailure)
        assertEquals(sampleNode(),store().currentNodes().single())
        assertEquals(rule,p.currentSettings().routingTemplates.single().rule)
        failWrite = false
        a.deleteNode("n1")
        assertTrue(store().currentGroups().single().nodeIds.isEmpty())
        a.deleteGroup(sampleGroup().id)
        val paused = OutboundRef(OutboundType.PROXY)
        val expected = rule.copy(wifiOutbound = paused, cellularOutbound = paused)
        assertEquals(expected,p.currentSettings().routingTemplates.single().rule)
        assertEquals(expected,p.currentSettings().rules.getValue("fixture.app"))
        assertTrue(store().currentGroups().isEmpty())
    }

    @Test fun portableDefaultsAndValidationAreAtomic() = runBlocking {
        val p = prefs()
        val store = ProxyNodeStore(tempDir.newFolder(), ControllableBackend(), ProxyNodeStore.StoreRuntimeState(),
            policies = p, onLogWarn = {}, onLogError = {})
        val root = JSONObject(String(PortableBackup.open(store.exportPortable(), null), Charsets.UTF_8))
        val custom = listOf("wifi", "cellular", "proxy")
        custom.forEach { root.remove(it + "CustomDns") }
        root.remove("autoStartDelaySec")
        p.setAutoStartDelaySec(30)
        p.setWifiDns(com.dualroute.app.model.WifiDnsMode.CUSTOM, "192.0.2.1")
        p.setCellularDns(com.dualroute.app.model.CellularDnsMode.CUSTOM, "192.0.2.2")
        p.setProxyDns(com.dualroute.app.model.ProxyDnsMode.CUSTOM, "192.0.2.3")
        var marks = 0
        suspend fun restore(doc: JSONObject) = store.restorePortable(PortableBackup.pack(doc.toString().toByteArray())) { marks++ }
        val before = p.currentSettings()
        for (n in custom) {
            for (bad in listOf(12345, JSONObject.NULL, true, JSONObject())) {
                assertTrue(runCatching { restore(JSONObject(root.toString()).put(n + "CustomDns", bad)) }.isFailure)
            }
            assertTrue(runCatching { restore(JSONObject(root.toString()).put(n + "DnsMode", "custom")) }.isFailure)
        }
        assertEquals(before, p.currentSettings())
        assertEquals(0, marks)
        restore(root)
        assertEquals(1, marks)
        val after = p.currentSettings()
        assertEquals(20, after.autoStartDelaySec)
        assertEquals(listOf("", "", ""), listOf(after.wifiCustomDns, after.cellularCustomDns, after.proxyCustomDns))
    }

    @Test fun cancellationAtCommitStillPublishesRestore() = runBlocking {
        var cancel: Job? = null
        val p = prefs { cancel?.cancel() }
        val store = ProxyNodeStore(tempDir.newFolder(), ControllableBackend(), ProxyNodeStore.StoreRuntimeState(),
            policies = p, onLogWarn = {}, onLogError = {})
        p.setAutoStartDelaySec(30)
        val bytes = store.exportPortable()
        p.setAutoStartDelaySec(15)
        var marks = 0
        val caller = launch {
            cancel = coroutineContext[Job]
            store.restorePortable(bytes) { marks++ }
        }
        caller.join()
        assertTrue(caller.isCancelled)
        assertEquals(1, marks)
        assertEquals(30, p.currentSettings().autoStartDelaySec)
    }

    @Test fun subscriptionEncodesOnlyQuerySpaces() {
        val base = "https://example.org/path%20one?"
        assertEquals(base + "k=a%20b+c%20d%2F&n=1#x y", subscriptionRequestUrl(base + "k=a b+c%20d%2F&n=1#x y"))
        assertEquals(base, subscriptionRequestUrl(base))
    }

    @Test fun manualProbeIsNotARouteFault() {
        val live = com.dualroute.app.model.ProxyHealthUi(pathKey = "k", kind = "WIFI", nodeId = "id",
            status = "HEALTHY", lastCheckedAt = 1)
        val bad = live.copy(status = "UNHEALTHY", lastCheckedAt = 2)
        val stats = com.dualroute.app.model.EngineStatsUi(nodeHealth = mapOf("k" to live), manualResults = mapOf("k" to bad))
        fun label(s: com.dualroute.app.model.EngineStatsUi) = com.dualroute.app.ui.healthLabel(s.displayHealth().getValue("k"))
        assertEquals("正常 · 测速失败", label(stats))
        assertEquals("测速失败", label(stats.copy(nodeHealth = emptyMap())))
        assertEquals("故障", label(stats.copy(nodeHealth = mapOf("k" to bad), manualResults = mapOf("k" to live.copy(lastCheckedAt = 3)))))
    }
}
