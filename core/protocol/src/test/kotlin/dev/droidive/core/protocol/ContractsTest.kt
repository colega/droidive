package dev.droidive.core.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolContractsTest {
    private val validType = """
        {
          "schemaVersion": 1,
          "taskId": "task-07",
          "revision": 1,
          "snapshotId": "snapshot-18",
          "tool": "type",
          "arguments": {"nodeRef": "n2", "text": "I'll be there in twenty minutes.", "mode": "replace"},
          "proposedRisk": "reversible_editing",
          "expectedEffect": {"kind": "field_text_equals", "recipient": "Morgan Example", "text": "I'll be there in twenty minutes."},
          "evidenceRefs": ["n1", "n2"]
        }
    """.trimIndent()

    @Test
    fun validProposalParsesStrictly() {
        val parsed = ExecutionProposalParser.parse(validType)
        assertTrue(parsed is ProposalParseResult.Valid)
        val proposal = (parsed as ProposalParseResult.Valid).proposal
        assertEquals(SemanticTool.TYPE, proposal.tool)
        assertEquals("n2", proposal.arguments.nodeRef)
        assertEquals(EffectKind.FIELD_TEXT_EQUALS, proposal.expectedEffect?.kind)
        assertEquals(1L, proposal.revision.value)
    }

    @Test
    fun extraApprovalPropertyAndMultipleProposalsAreRejected() {
        val withApproval = validType.replace("\"schemaVersion\": 1,", "\"schemaVersion\": 1, \"approved\": true,")
        assertTrue(ExecutionProposalParser.parse(withApproval) is ProposalParseResult.Rejected)
        val array = "[$validType]"
        assertTrue(ExecutionProposalParser.parse(array) is ProposalParseResult.Rejected)
        val extraEffect = validType.replace("\"kind\": \"field_text_equals\"", "\"kind\": \"field_text_equals\", \"approved\": true")
        assertTrue(ExecutionProposalParser.parse(extraEffect) is ProposalParseResult.Rejected)
    }

    @Test
    fun unsupportedToolsArgumentsAndBoundsAreRejected() {
        assertTrue(ExecutionProposalParser.parse(validType.replace("\"type\"", "\"launch_telegram\"")).let { it is ProposalParseResult.Rejected })
        assertTrue(ExecutionProposalParser.parse(validType.replace("\"tool\": \"type\"", "\"tool\": \"tap\"")) is ProposalParseResult.Rejected)
        assertTrue(ExecutionProposalParser.parse(validType.replace("\"mode\": \"replace\"", "\"mode\": \"overwrite\"")) is ProposalParseResult.Rejected)
        assertTrue(ExecutionProposalParser.parse(validType.replace("\"nodeRef\": \"n2\"", "\"nodeRef\": \"button-send\"")) is ProposalParseResult.Rejected)
        val wrongKey = ExecutionProposalParser.parse(validType.replace("\"tool\": \"type\"", "\"tool\": \"tap\"").replace("\"nodeRef\": \"n2\"", "\"ref\": \"n2\""))
        assertTrue(wrongKey is ProposalParseResult.Rejected)
        val message = (wrongKey as ProposalParseResult.Rejected).reason
        assertTrue(message.contains("Allowed arguments: nodeRef"))
        assertTrue(message.contains("nodeRef"))
        assertTrue(ExecutionProposalParser.parse(validType.replace("\"nodeRef\": \"n2\"", "\"nodeRef\": \"n2\", \"extra\": \"x\"")) is ProposalParseResult.Rejected)
        assertTrue(ExecutionProposalParser.parse(validType.replace("\"kind\": \"field_text_equals\"", "\"kind\": \"mystery\"")) is ProposalParseResult.Rejected)
        assertTrue(ExecutionProposalParser.parse(validType.replace("\"schemaVersion\": 1", "\"schemaVersion\": 2")) is ProposalParseResult.Rejected)
        assertTrue(ExecutionProposalParser.parse("{\"schemaVersion\":1,\"taskId\":\"t\",\"revision\":1,\"tool\":\"tap\",\"arguments\":{\"nodeRef\":\"n1\"}}") is ProposalParseResult.Rejected)
    }

    @Test
    fun actionNarrationIsParsedAndTrimmed() {
        val withNarration = validType.replace(
            "\"evidenceRefs\": [\"n1\", \"n2\"]",
            "\"evidenceRefs\": [\"n1\", \"n2\"], \"narration\": \"  Typing the draft message.  \"",
        )
        val parsed = ExecutionProposalParser.parse(withNarration)
        assertTrue(parsed is ProposalParseResult.Valid)
        assertEquals("Typing the draft message.", (parsed as ProposalParseResult.Valid).proposal.narration)
    }

    @Test
    fun evidenceReferencesAcceptSnapshotQualifiedAndSnapshotForms() {
        val withQualified = validType.replace(
            "\"evidenceRefs\": [\"n1\", \"n2\"]",
            "\"evidenceRefs\": [\"snapshot-18:n2\", \"snapshot-18\"]",
        )
        val parsed = ExecutionProposalParser.parse(withQualified)
        assertTrue(parsed is ProposalParseResult.Valid)
        assertEquals(
            listOf("snapshot-18:n2", "snapshot-18"),
            (parsed as ProposalParseResult.Valid).proposal.evidenceRefs,
        )
        val invalid = validType.replace("\"evidenceRefs\": [\"n1\", \"n2\"]", "\"evidenceRefs\": [\"Phone app\"]")
        val rejected = ExecutionProposalParser.parse(invalid)
        assertTrue(rejected is ProposalParseResult.Rejected)
        assertTrue((rejected as ProposalParseResult.Rejected).reason.contains("Phone app"))
    }

    @Test
    fun oversizedOrMalformedProposalsAreRejectedBeforeDispatch() {
        val huge = validType.replace("I'll be there in twenty minutes.", "x".repeat(20_000))
        val result = ExecutionProposalParser.parse(huge)
        assertTrue(result is ProposalParseResult.Rejected)
        assertTrue(ExecutionProposalParser.parse("not json") is ProposalParseResult.Rejected)
        assertTrue(ExecutionProposalParser.parse("{}") is ProposalParseResult.Rejected)
        val nonStringEffect = validType.replace("\"recipient\": \"Morgan Example\"", "\"recipient\": {\"nested\": true}")
        val parsed = ExecutionProposalParser.parse(nonStringEffect)
        // Non-string optional fields are safely treated as absent rather than throwing.
        assertTrue(parsed is ProposalParseResult.Valid)
    }
}

class MemoryContractsTest {
    private fun candidate(
        sourceType: String = "explicit_statement",
        confidence: String = "1.0",
        evidence: String = """[{"sessionId":"session-01","turnId":"turn-08"}]""",
        extra: String = "",
    ) = """
        {
          "schemaVersion": 1,
          "summary": "Synthetic conversation summary.",
          "candidates": [
            {
              "subject": "user",
              "predicate": "preferred_messaging_channel",
              "scope": {"relationship": "mother"},
              "value": "Telegram",
              "sourceType": "$sourceType",
              "confidence": $confidence,
              "evidence": $evidence
              $extra
            }
          ]
        }
    """.trimIndent()

    @Test
    fun validExtractionParsesWithProvenanceAndEvidence() {
        val outcome = MemoryExtractionParser.parse(candidate())
        assertTrue(outcome is MemoryExtractionParseOutcome.Valid)
        val result = (outcome as MemoryExtractionParseOutcome.Valid).result
        assertEquals("Synthetic conversation summary.", result.summary)
        val fact = result.candidates.single()
        assertEquals("mother", fact.relationship)
        assertEquals("explicit_statement", fact.sourceType)
        assertEquals("session-01", fact.evidence.single().sessionId)
        assertEquals("turn-08", fact.evidence.single().turnId.value)
    }

    @Test
    fun guessesMissingEvidenceAndInvalidConfidenceAreRejected() {
        assertTrue(MemoryExtractionParser.parse(candidate(sourceType = "assistant_guess")) is MemoryExtractionParseOutcome.Rejected)
        assertTrue(MemoryExtractionParser.parse(candidate(evidence = "[]")) is MemoryExtractionParseOutcome.Rejected)
        assertTrue(MemoryExtractionParser.parse(candidate(evidence = "[{\"sessionId\":\"s\"}]")) is MemoryExtractionParseOutcome.Rejected)
        assertTrue(MemoryExtractionParser.parse(candidate(confidence = "1.5")) is MemoryExtractionParseOutcome.Rejected)
        assertTrue(MemoryExtractionParser.parse(candidate(confidence = "-0.1")) is MemoryExtractionParseOutcome.Rejected)
    }

    @Test
    fun unknownPropertiesAndOversizedPayloadsAreRejected() {
        assertTrue(MemoryExtractionParser.parse(candidate(extra = ", \"approved\": true")) is MemoryExtractionParseOutcome.Rejected)
        assertTrue(MemoryExtractionParser.parse(candidate().replace("\"schemaVersion\": 1,", "\"schemaVersion\": 1, \"extra\": 1,")) is MemoryExtractionParseOutcome.Rejected)
        assertTrue(MemoryExtractionParser.parse(candidate().replace("preferred_messaging_channel", "Not Valid Predicate")) is MemoryExtractionParseOutcome.Rejected)
        assertTrue(MemoryExtractionParser.parse("x".repeat(70_000)) is MemoryExtractionParseOutcome.Rejected)
        assertTrue(MemoryExtractionParser.parse("{\"schemaVersion\":1,\"summary\":{\"bad\":1},\"candidates\":[]}") is MemoryExtractionParseOutcome.Rejected)
    }
}
