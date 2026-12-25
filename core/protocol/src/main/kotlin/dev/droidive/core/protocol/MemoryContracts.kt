package dev.droidive.core.protocol

import dev.droidive.core.domain.TurnId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

data class MemoryEvidenceRef(
    val sessionId: String,
    val turnId: TurnId,
)

data class MemoryCandidate(
    val subject: String,
    val predicate: String,
    val relationship: String?,
    val value: String,
    val sourceType: String,
    val confidence: Double,
    val evidence: List<MemoryEvidenceRef>,
)

data class ExtractionParseResult(
    val summary: String?,
    val candidates: List<MemoryCandidate>,
)

sealed interface MemoryExtractionParseOutcome {
    data class Valid(val result: ExtractionParseResult) : MemoryExtractionParseOutcome
    data class Rejected(val reason: String) : MemoryExtractionParseOutcome
}

/**
 * Strict memory extraction contract. Only explicit statements, supported historical observations,
 * and inferred habits may be returned; unsupported guesses are rejected.
 */
object MemoryExtractionParser {
    private val topKeys = setOf("schemaVersion", "summary", "candidates")
    private val candidateKeys = setOf("subject", "predicate", "scope", "value", "sourceType", "confidence", "evidence")
    private val scopeKeys = setOf("relationship", "application", "category")
    private val evidenceKeys = setOf("sessionId", "turnId")
    private val allowedSourceTypes = setOf("explicit_statement", "inferred_habit", "observation")
    private val predicatePattern = Regex("^[a-z][a-z0-9_]{1,60}$")

    fun parse(raw: String): MemoryExtractionParseOutcome {
        if (raw.toByteArray(Charsets.UTF_8).size > 64 * 1024) {
            return MemoryExtractionParseOutcome.Rejected("Extraction response exceeds the allowed size.")
        }
        val root = try {
            Json.parseToJsonElement(raw)
        } catch (_: Exception) {
            return MemoryExtractionParseOutcome.Rejected("Extraction response is not valid JSON.")
        }
        val obj = root as? JsonObject ?: return MemoryExtractionParseOutcome.Rejected("Extraction response must be an object.")
        val unknownTop = obj.keys - topKeys
        if (unknownTop.isNotEmpty()) return MemoryExtractionParseOutcome.Rejected("Unsupported extraction properties.")
        val version = (obj["schemaVersion"] as? JsonPrimitive)?.content?.toIntOrNull()
        if (version != 1) return MemoryExtractionParseOutcome.Rejected("Unsupported extraction schemaVersion.")
        val summary = when (val summaryElement = obj["summary"]) {
            null, is JsonNull -> null
            is JsonPrimitive -> summaryElement.content.takeIf { it.length <= 2_000 }
                ?: return MemoryExtractionParseOutcome.Rejected("Summary is too long.")
            else -> return MemoryExtractionParseOutcome.Rejected("Invalid summary.")
        }
        val candidatesElement = obj["candidates"] as? JsonArray
            ?: return MemoryExtractionParseOutcome.Rejected("Missing candidates array.")
        if (candidatesElement.size > 50) return MemoryExtractionParseOutcome.Rejected("Too many memory candidates.")
        val candidates = mutableListOf<MemoryCandidate>()
        for (element in candidatesElement) {
            val candidateObj = element as? JsonObject
                ?: return MemoryExtractionParseOutcome.Rejected("Candidate must be an object.")
            val unknown = candidateObj.keys - candidateKeys
            if (unknown.isNotEmpty()) return MemoryExtractionParseOutcome.Rejected("Unsupported candidate properties.")
            val subject = stringOrNull(candidateObj["subject"], "subject", 100)?.takeIf { it.isNotBlank() }
                ?: return MemoryExtractionParseOutcome.Rejected("Candidate subject is required.")
            val predicate = stringOrNull(candidateObj["predicate"], "predicate", 80)?.takeIf { predicatePattern.matches(it) }
                ?: return MemoryExtractionParseOutcome.Rejected("Candidate predicate is invalid.")
            val value = stringOrNull(candidateObj["value"], "value", 500)?.takeIf { it.isNotBlank() }
                ?: return MemoryExtractionParseOutcome.Rejected("Candidate value is required.")
            val sourceType = stringOrNull(candidateObj["sourceType"], "sourceType", 40)
                ?: return MemoryExtractionParseOutcome.Rejected("Candidate sourceType is required.")
            if (sourceType !in allowedSourceTypes) {
                return MemoryExtractionParseOutcome.Rejected("Unsupported memory sourceType: $sourceType.")
            }
            val confidence = (candidateObj["confidence"] as? JsonPrimitive)?.content?.toDoubleOrNull()
                ?: return MemoryExtractionParseOutcome.Rejected("Candidate confidence is invalid.")
            if (confidence < 0.0 || confidence > 1.0) return MemoryExtractionParseOutcome.Rejected("Confidence must be between 0 and 1.")
            var relationship: String? = null
            candidateObj["scope"]?.let { scopeElement ->
                if (scopeElement !is JsonNull) {
                    val scope = scopeElement as? JsonObject
                        ?: return MemoryExtractionParseOutcome.Rejected("Candidate scope must be an object.")
                    if ((scope.keys - scopeKeys).isNotEmpty()) {
                        return MemoryExtractionParseOutcome.Rejected("Unsupported scope properties.")
                    }
                    relationship = stringOrNull(scope["relationship"], "relationship", 100)
                }
            }
            val evidenceArray = candidateObj["evidence"] as? JsonArray
                ?: return MemoryExtractionParseOutcome.Rejected("Candidate evidence is required.")
            if (evidenceArray.isEmpty() || evidenceArray.size > 20) {
                return MemoryExtractionParseOutcome.Rejected("Candidate evidence must contain 1 to 20 references.")
            }
            val evidence = evidenceArray.map { ev ->
                val evObj = ev as? JsonObject
                    ?: return MemoryExtractionParseOutcome.Rejected("Evidence entry must be an object.")
                if ((evObj.keys - evidenceKeys).isNotEmpty()) {
                    return MemoryExtractionParseOutcome.Rejected("Unsupported evidence properties.")
                }
                val sessionId = stringOrNull(evObj["sessionId"], "sessionId", 120)?.takeIf { it.isNotBlank() }
                    ?: return MemoryExtractionParseOutcome.Rejected("Evidence sessionId is required.")
                val turnId = stringOrNull(evObj["turnId"], "turnId", 120)?.takeIf { it.isNotBlank() }
                    ?: return MemoryExtractionParseOutcome.Rejected("Evidence turnId is required.")
                MemoryEvidenceRef(sessionId, TurnId(turnId))
            }
            candidates.add(MemoryCandidate(subject, predicate, relationship, value, sourceType, confidence, evidence))
        }
        return MemoryExtractionParseOutcome.Valid(ExtractionParseResult(summary, candidates))
    }

    private fun stringOrNull(element: kotlinx.serialization.json.JsonElement?, key: String, max: Int): String? {
        if (element == null || element is JsonNull) return null
        val primitive = element as? JsonPrimitive ?: return null
        val value = primitive.content
        if (value.length > max) return null
        return value
    }
}
