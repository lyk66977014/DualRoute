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
}
