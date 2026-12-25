package dev.droidive.runtime.openai

import dev.droidive.core.domain.ApiProvider
import dev.droidive.core.domain.PricingCatalogs

/**
 * Provider-specific endpoint, model, and pricing identifiers. Wire names remain confined to the
 * provider adapter module; the rest of the application uses [ApiProvider].
 */
data class ProviderConfig(
    val provider: ApiProvider,
    val usageProvider: String,
    val pricingVersion: String,
    val responsesBaseUrl: String,
    val executionModel: String,
    val memoryModel: String,
    val voiceEndpoint: String,
    val voiceModel: String,
    val voicePricingModel: String,
)

object ProviderConfigs {
    const val OPENROUTER_PRICING_VERSION = "openrouter-2026-12-25"
    const val OPENAI_VALIDATION_BASE_URL = "https://api.openai.com"
    const val OPENAI_VALIDATION_PATH = "/v1/models"
    const val OPENROUTER_VALIDATION_BASE_URL = "https://openrouter.ai"
    const val OPENROUTER_VALIDATION_PATH = "/api/v1/key"
    const val OPENROUTER_VOICE_ENDPOINT =
        "wss://openrouter.ai/api/alpha/realtime?model=openai%2Fgpt-live-1.2"
    private const val OPENROUTER_RESPONSES_BASE_URL = "https://openrouter.ai/api"

    fun forProvider(provider: ApiProvider): ProviderConfig = when (provider) {
        ApiProvider.OPENAI -> ProviderConfig(
            provider = provider,
            usageProvider = "openai",
            pricingVersion = PricingCatalogs.PUBLISHED_VERSION,
            responsesBaseUrl = "https://api.openai.com",
            executionModel = "gpt-5.4-mini",
            memoryModel = "gpt-5.4-mini",
            voiceEndpoint = GptLiveProtocol.DEFAULT_ENDPOINT,
            voiceModel = GptLiveProtocol.MODEL_ID,
            voicePricingModel = GptLiveProtocol.MODEL_ID,
        )
        ApiProvider.OPENROUTER -> ProviderConfig(
            provider = provider,
            usageProvider = "openrouter",
            pricingVersion = OPENROUTER_PRICING_VERSION,
            responsesBaseUrl = OPENROUTER_RESPONSES_BASE_URL,
            executionModel = "openai/gpt-5.4-mini",
            memoryModel = "openai/gpt-5.4-mini",
            voiceEndpoint = OPENROUTER_VOICE_ENDPOINT,
            voiceModel = GptLiveProtocol.MODEL_ID,
            voicePricingModel = "openai/gpt-live-1.2",
        )
    }
}
