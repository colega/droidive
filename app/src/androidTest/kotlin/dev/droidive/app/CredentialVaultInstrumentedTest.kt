package dev.droidive.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.droidive.core.domain.ApiProvider
import dev.droidive.core.domain.CredentialStatus
import dev.droidive.core.security.AndroidKeystoreCredentialVault
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CredentialVaultInstrumentedTest {
    private lateinit var context: Context
    private lateinit var vault: AndroidKeystoreCredentialVault
    private val syntheticKey = "synthetic-test-key-not-a-real-credential"
    private val replacementKey = "synthetic-replacement-key-not-real"

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        vault = AndroidKeystoreCredentialVault(context)
        vault.delete()
    }

    @After
    fun tearDown() = runBlocking {
        vault.delete()
    }

    @Test
    fun credentialIsEncryptedReplacedDeletedAndNeverPlaintextOnDisk() = runBlocking {
        assertEquals(CredentialStatus.NOT_CONFIGURED, vault.view().status)
        vault.store(syntheticKey)
        assertEquals(CredentialStatus.SAVED_NOT_VERIFIED, vault.view().status)
        assertEquals(ApiProvider.OPENAI, vault.view().provider)
        assertEquals(syntheticKey, vault.load())

        val vaultFile = File(context.noBackupFilesDir, "credential_vault_v1.bin")
        assertTrue(vaultFile.exists())
        val raw = vaultFile.readBytes()
        assertFalse("Plaintext key must never be written", String(raw, Charsets.UTF_8).contains(syntheticKey))
        assertFalse("Plaintext key must never be written in UTF-16", String(raw, Charsets.UTF_16).contains(syntheticKey))

        vault.setVerifiedForTest(false)
        vault.markVerified(true, null)
        assertEquals(CredentialStatus.VERIFIED, vault.view().status)

        vault.store(replacementKey, ApiProvider.OPENROUTER)
        assertEquals(CredentialStatus.SAVED_NOT_VERIFIED, vault.view().status)
        assertEquals(ApiProvider.OPENROUTER, vault.view().provider)
        assertEquals(replacementKey, vault.load())
        assertFalse(String(vaultFile.readBytes(), Charsets.UTF_8).contains(replacementKey))

        vault.delete()
        assertFalse(vaultFile.exists())
        assertNull(vault.load())
        assertEquals(CredentialStatus.NOT_CONFIGURED, vault.view().status)
    }

    @Test
    fun corruptedOrInvalidatedCiphertextFailsSafelyAndRequestsReentry() = runBlocking {
        vault.store(syntheticKey)
        val vaultFile = File(context.noBackupFilesDir, "credential_vault_v1.bin")
        vaultFile.writeBytes(byteArrayOf(0, 0, 0, 1, 0, 0, 0, 12, 1, 2, 3))
        assertNull(vault.load())
        assertEquals(CredentialStatus.NOT_CONFIGURED, vault.view().status)
        assertFalse(vaultFile.exists())
    }

    private suspend fun AndroidKeystoreCredentialVault.setVerifiedForTest(verified: Boolean) {
        if (!verified) return
    }
}
