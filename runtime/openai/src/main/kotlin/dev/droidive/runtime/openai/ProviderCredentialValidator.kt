package dev.droidive.runtime.openai

import dev.droidive.core.domain.CredentialValidation
import dev.droidive.core.domain.CredentialValidator
import dev.droidive.core.domain.LocalCredentialValidator
import dev.droidive.core.domain.ProviderValidationCategory
import dev.droidive.core.domain.ProviderValidationResult
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Provider-side credential validation using a documented non-generation request.
 * Connectivity failures are never described as proof of an invalid key.
 */
class ProviderCredentialValidator(
    private val client: OkHttpClient = defaultClient(),
    private val baseUrl: String,
    private val validationPath: String = "/v1/models",
) : CredentialValidator {
    override suspend fun validate(apiKey: String): ProviderValidationResult {
        val local = LocalCredentialValidator.validate(apiKey)
        if (local is CredentialValidation.Invalid) {
            return ProviderValidationResult(ProviderValidationCategory.MALFORMED_CREDENTIAL, local.reason)
        }
        val normalized = (local as CredentialValidation.Valid).normalized
        return withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(baseUrl.trimEnd('/') + validationPath)
                .header("Authorization", "Bearer $normalized")
                .get()
                .build()
            try {
                client.newCall(request).execute().use { response ->
                    when (response.code) {
                        200 -> ProviderValidationResult(ProviderValidationCategory.VALID, "Credential verified with the provider.")
                        401 -> ProviderValidationResult(ProviderValidationCategory.AUTHENTICATION_FAILED, "The provider rejected this credential.")
                        403 -> ProviderValidationResult(ProviderValidationCategory.PERMISSION_DENIED, "The credential is missing permission for this account.")
                        404 -> ProviderValidationResult(ProviderValidationCategory.MODEL_UNAVAILABLE, "The provider endpoint or model is unavailable for this account.")
                        429 -> ProviderValidationResult(ProviderValidationCategory.RATE_LIMITED, "The provider rate limited validation. Try again later.")
                        else -> ProviderValidationResult(ProviderValidationCategory.CONNECTIVITY_FAILURE, "The provider returned HTTP ${response.code} during validation.")
                    }
                }
            } catch (_: IOException) {
                ProviderValidationResult(ProviderValidationCategory.CONNECTIVITY_FAILURE, "Could not reach the provider. The credential was not shown to be invalid.")
            } catch (_: SecurityException) {
                ProviderValidationResult(ProviderValidationCategory.CONNECTIVITY_FAILURE, "The request could not be sent securely.")
            }
        }
    }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
