package dev.droidive.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dev.droidive.core.domain.ApiProvider
import dev.droidive.core.domain.CredentialValidation
import dev.droidive.core.domain.CredentialStatus
import dev.droidive.core.domain.CredentialVault
import dev.droidive.core.domain.CredentialView
import dev.droidive.core.domain.LocalCredentialValidator
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.time.Instant
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class CredentialStorageException(message: String) : Exception(message)

/**
 * Personal API credential vault backed by a non-exportable Android Keystore AES key. Only
 * ciphertext, a fresh GCM nonce, and a format version are persisted, in backup-excluded private
 * storage under noBackupFilesDir.
 */
class AndroidKeystoreCredentialVault(private val context: Context) : CredentialVault {
    private val lock = Any()
    private val credentialFile = File(context.noBackupFilesDir, "credential_vault_v1.bin")
    private val metadataFile = File(context.noBackupFilesDir, "credential_meta_v1.txt")

    override suspend fun store(apiKey: String, provider: ApiProvider) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            when (val validation = LocalCredentialValidator.validate(apiKey)) {
                is CredentialValidation.Invalid -> throw CredentialStorageException(validation.reason)
                is CredentialValidation.Valid -> storeLocked(validation.normalized, provider)
            }
        }
    }

    override suspend fun load(): String? = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (!credentialFile.exists()) return@synchronized null
            try {
                val key = getOrCreateKey(forceCreate = false) ?: run {
                    clearUnusableCiphertext()
                    return@synchronized null
                }
                val payload = readPayload()
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, payload.nonce))
                val plaintext = cipher.doFinal(payload.ciphertext)
                String(plaintext, Charsets.UTF_8)
            } catch (_: GeneralSecurityException) {
                clearUnusableCiphertext()
                null
            } catch (_: IllegalArgumentException) {
                clearUnusableCiphertext()
                null
            } catch (_: Exception) {
                clearUnusableCiphertext()
                null
            }
        }
    }

    override suspend fun delete() = withContext(Dispatchers.IO) {
        synchronized(lock) {
            credentialFile.delete()
            metadataFile.delete()
            try {
                val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
                if (keyStore.containsAlias(KEY_ALIAS)) keyStore.deleteEntry(KEY_ALIAS)
            } catch (_: GeneralSecurityException) {
                // The alias may already be inaccessible; the ciphertext was still deleted.
            }
        }
    }

    override suspend fun view(): CredentialView = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (!credentialFile.exists()) return@synchronized CredentialView(CredentialStatus.NOT_CONFIGURED)
            readMetadata()
        }
    }

    override suspend fun markVerified(verified: Boolean, failureCategory: String?) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (!credentialFile.exists()) return@synchronized
            writeMetadata(
                readMetadata().copy(
                    status = if (verified) CredentialStatus.VERIFIED else CredentialStatus.REJECTED,
                    lastValidatedAtUtc = Instant.now(),
                    failureCategory = failureCategory,
                )
            )
        }
    }

    private fun storeLocked(credential: String, provider: ApiProvider) {
        val key = getOrCreateKey(forceCreate = true)
            ?: throw CredentialStorageException("Secure credential storage is unavailable.")
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val nonce = cipher.iv
            val ciphertext = cipher.doFinal(credential.toByteArray(Charsets.UTF_8))
            val temp = File(credentialFile.parentFile, credentialFile.name + ".tmp")
            DataOutputStream(FileOutputStream(temp)).use { out ->
                out.writeInt(FORMAT_VERSION)
                out.writeInt(nonce.size)
                out.write(nonce)
                out.writeInt(ciphertext.size)
                out.write(ciphertext)
                out.flush()
            }
            Files.move(temp.toPath(), credentialFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            writeMetadata(CredentialView(CredentialStatus.SAVED_NOT_VERIFIED, provider = provider))
        } catch (_: GeneralSecurityException) {
            throw CredentialStorageException("The credential could not be encrypted securely.")
        }
    }

    private data class EncryptedPayload(val nonce: ByteArray, val ciphertext: ByteArray)

    private fun readPayload(): EncryptedPayload {
        DataInputStream(FileInputStream(credentialFile)).use { input ->
            val version = input.readInt()
            if (version != FORMAT_VERSION) throw CredentialStorageException("Unsupported credential storage version.")
            val nonceLength = input.readInt()
            if (nonceLength !in 12..16) throw CredentialStorageException("Invalid credential nonce.")
            val nonce = ByteArray(nonceLength).also { input.readFully(it) }
            val cipherLength = input.readInt()
            if (cipherLength <= 0 || cipherLength > 16 * 1024) throw CredentialStorageException("Invalid credential length.")
            val ciphertext = ByteArray(cipherLength).also { input.readFully(it) }
            return EncryptedPayload(nonce, ciphertext)
        }
    }

    private fun getOrCreateKey(forceCreate: Boolean): SecretKey? {
        return try {
            val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (!forceCreate && !keyStore.containsAlias(KEY_ALIAS)) return null
            val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            if (existing != null) return existing
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(false)
                .setRandomizedEncryptionRequired(true)
                .build()
            generator.init(spec)
            generator.generateKey()
        } catch (_: GeneralSecurityException) {
            null
        }
    }

    private fun clearUnusableCiphertext() {
        credentialFile.delete()
        metadataFile.delete()
        try {
            val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (keyStore.containsAlias(KEY_ALIAS)) keyStore.deleteEntry(KEY_ALIAS)
        } catch (_: GeneralSecurityException) {
            // Best effort; the unusable ciphertext is already removed.
        }
    }

    private fun readMetadata(): CredentialView {
        if (!metadataFile.exists()) return CredentialView(CredentialStatus.SAVED_NOT_VERIFIED)
        return try {
            val lines = metadataFile.readLines()
            val status = lines.getOrNull(0)?.let { runCatching { CredentialStatus.valueOf(it) }.getOrNull() }
                ?: CredentialStatus.SAVED_NOT_VERIFIED
            val at = lines.getOrNull(1)?.toLongOrNull()?.let { Instant.ofEpochMilli(it) }
            val category = lines.getOrNull(2)?.takeIf { it.isNotBlank() }
            val provider = lines.getOrNull(3)?.let { runCatching { ApiProvider.valueOf(it) }.getOrNull() }
                ?: ApiProvider.OPENAI
            CredentialView(status, at, category, provider)
        } catch (_: Exception) {
            CredentialView(CredentialStatus.SAVED_NOT_VERIFIED)
        }
    }

    private fun writeMetadata(view: CredentialView) {
        val content = listOf(
            view.status.name,
            view.lastValidatedAtUtc?.toEpochMilli()?.toString() ?: "",
            view.failureCategory.orEmpty(),
            view.provider.name,
        ).joinToString("\n")
        metadataFile.writeText(content)
    }

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "droidive.credential.vault.key.v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val FORMAT_VERSION = 1
    }
}
