package dev.droidive.runtime.openai

import dev.droidive.core.domain.ProviderValidationCategory
import dev.droidive.core.domain.TokenUsage
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

sealed interface ResponsesApiResult {
    data class Success(
        val responseId: String?,
        val jsonText: String?,
        val tokenUsage: TokenUsage?,
    ) : ResponsesApiResult

    data class Failure(
        val category: ProviderValidationCategory,
        val sanitizedMessage: String,
    ) : ResponsesApiResult
}

/**
 * Minimal direct adapter for the OpenAI Responses API using structured outputs. No SDK hides usage
 * events, cancellation, or transport lifecycle, and complete request bodies are never logged.
 */
class OpenAiResponsesClient(
    private val client: OkHttpClient = defaultClient(),
    private val baseUrl: String = "https://api.openai.com",
) {
    suspend fun createStructuredJson(
        apiKey: String,
        model: String,
        instructions: String,
        input: String,
        schemaName: String,
        schemaJson: String,
    ): ResponsesApiResult = withContext(Dispatchers.IO) {
        val schemaElement = try {
            Json.parseToJsonElement(schemaJson)
        } catch (_: Exception) {
            return@withContext ResponsesApiResult.Failure(ProviderValidationCategory.MALFORMED_CREDENTIAL, "Internal response schema was not valid JSON.")
        }
        val body = buildJsonObject {
            put("model", model)
            put("instructions", instructions)
            put("input", input)
            put("store", false)
            putJsonObject("text") {
                putJsonObject("format") {
                    put("type", "json_schema")
                    put("name", schemaName)
                    put("schema", schemaElement)
                    // Strict mode rejects free-form generic tool arguments and nullable decision
                    // branches. The client parser enforces the same schema before any use.
                    put("strict", false)
                }
            }
        }.toString()
        val request = Request.Builder()
            .url(baseUrl.trimEnd('/') + "/v1/responses")
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .post(body.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        try {
            client.newCall(request).execute().use { response ->
                val responseBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val category = when (response.code) {
                        400, 422 -> ProviderValidationCategory.MALFORMED_CREDENTIAL
                        401 -> ProviderValidationCategory.AUTHENTICATION_FAILED
                        403 -> ProviderValidationCategory.PERMISSION_DENIED
                        404 -> ProviderValidationCategory.MODEL_UNAVAILABLE
                        429 -> ProviderValidationCategory.RATE_LIMITED
                        else -> ProviderValidationCategory.CONNECTIVITY_FAILURE
                    }
                    return@withContext ResponsesApiResult.Failure(category, "The reasoning provider returned HTTP ${response.code}.")
                }
                parseResponse(responseBody)
            }
        } catch (_: IOException) {
            ResponsesApiResult.Failure(ProviderValidationCategory.CONNECTIVITY_FAILURE, "Could not reach the reasoning provider.")
        } catch (_: SecurityException) {
            ResponsesApiResult.Failure(ProviderValidationCategory.CONNECTIVITY_FAILURE, "The reasoning request could not be sent securely.")
        }
    }

    private fun parseResponse(body: String): ResponsesApiResult {
        val root = try {
            Json.parseToJsonElement(body) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return ResponsesApiResult.Failure(ProviderValidationCategory.CONNECTIVITY_FAILURE, "The reasoning provider returned an unreadable response.")
        val responseId = (root["id"] as? JsonPrimitive)?.content
        val usage = root["usage"] as? JsonObject
        val inputTokens = (usage?.get("input_tokens") as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L
        val outputTokens = (usage?.get("output_tokens") as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L
        val cachedTokens = ((usage?.get("input_tokens_details") as? JsonObject)?.get("cached_tokens") as? JsonPrimitive)
            ?.content?.toLongOrNull() ?: 0L
        val tokenUsage = if (usage != null) TokenUsage(inputTokens, cachedTokens, outputTokens) else null
        val text = extractOutputText(root)
        return ResponsesApiResult.Success(responseId, text, tokenUsage)
    }

    private fun extractOutputText(root: JsonObject): String? {
        val direct = (root["output_text"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (!direct.isNullOrBlank()) return direct
        val output = root["output"] as? JsonArray ?: return null
        val builder = StringBuilder()
        for (item in output) {
            val itemObj = item as? JsonObject ?: continue
            val content = itemObj["content"] as? JsonArray ?: continue
            for (part in content) {
                val partObj = part as? JsonObject ?: continue
                val type = (partObj["type"] as? JsonPrimitive)?.content
                if (type == "output_text" || type == "text") {
                    val text = (partObj["text"] as? JsonPrimitive)?.content
                    if (text != null) builder.append(text)
                }
            }
        }
        return builder.toString().takeIf { it.isNotBlank() }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
