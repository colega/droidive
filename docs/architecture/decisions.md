# Architecture decision records

## ADR-01: Direct BYOK without a project server

**Decision.** Connect directly from Android to the selected provider (OpenAI or OpenRouter) using the owner's personal API key. No project-operated backend, proxy, or credential broker exists. The credential vault stores the selected provider with the key.

**Reason.** Confirmed owner requirement. Android Keystore protects the credential at rest with AES-GCM and a non-exportable key. Ciphertext, nonce, and format version only are stored in backup-excluded `noBackupFilesDir`.

**Trade-off.** A mobile client cannot prevent every runtime extraction; the UI discloses this residual risk, uses a secure window, avoids logging or restoring the field, and documents revocation/rotation. Replacing or deleting a key stops live sessions first.

## ADR-02: Voice transport selection and fallback

**Decision.** Implement the normalized `VoiceTransport` boundary and the documented GPT-Live 1.2 WebSocket candidate baseline first. Do not implement three speculative production transports.

**Wire baseline implemented.** OpenAI: `wss://api.openai.com/v1/live/sessions`. OpenRouter: `wss://openrouter.ai/api/alpha/realtime?model=openai%2Fgpt-live-1.2` (alpha). Both use `session.start` with a nested `session` object and `audio.format`/`audio.output` configuration; wait for `session.started`; stream `session.input_audio.append` with Base64 mono PCM16 at 24 kHz; receive `session.output_audio.delta`, `session.input_transcript.delta`, and `session.output_transcript.delta`; handle `session.delegation.created`; send silent context through `session.thinking.append`; consume `session.usage.updated`; and finish with `session.close`/`session.closed`. Transcript deltas have no provider turn identity or done event, so the decoder groups them into client turns by speaker transitions and close.

**Live assumptions not validated.** A basic OpenAI session start and clean close were verified against an owner-authorized account on 2026-12-25. Full-duplex audio behavior, provider interruption procedure, context update delivery, complete usage breakdown, and real latency remain unvalidated (`LV-01..LV-04`).

**Interruption.** Obsolete audio is flushed locally and provider output is suppressed until the next user turn. No synthetic provider interruption event is invented. The documented provider-supported procedure must be confirmed during LV-01; if not reliable, reset the output stream or session without replaying effects.

**Fallback strategy.** Realtime or separate transcription/reasoning/synthesis transports are deferred until a demonstrated criterion failure. Interfaces are provider-neutral.

## ADR-03: Accessibility-only perception and execution

**Decision.** Use `AccessibilityService` exclusively for observation and supported node/global actions. No screenshots, coordinate gestures, root, private APIs, package-manager launches, app-specific selectors, or app adapters.

**Read-only boundary.** `SnapshotSanitizer` produces deterministic compacted, redacted `AccessibleSnapshot` JSON. `AccessibilitySnapshotCollector` traverses only on demand with node/depth/time/size limits. No continuous snapshot upload or persistence occurs. Phase 2 logic consumes `ScreenObserver` without an executor; the generic executor is separate and is wired only for phase 3 execution.

**Launcher-mediated opening.** `open_app` uses global Home then semantic launcher item matching. It returns a safe failure if the launcher exposes no unambiguous entry. No package enumeration or app-specific deep links are used.

## ADR-04: Client-owned authorization

**Decision.** Compute effective risk on the client as the maximum of mandatory risk and model-proposed risk. Sensitive actions (send/share/publish/delete/purchase/transfer/submit) and unknown actions require approval. Credential entry, permission grants, authentication bypass, and protected security-control changes are prohibited.

**Approval binding.** A non-serializable single-use approval is bound to session generation, task ID/revision, action, exact tool/target/effect, application, window, screen fingerprint, target fingerprint, and locally constructed prompt text. It expires 20 seconds after the prompt is fully presented. It is invalidated by recipient/content/target/effect/screen/app/window change, revision change, lock, accessibility loss, disconnect, speech interruption, refusal, cancellation, consumption, or expiry.

**Critical wording.** Android `TextToSpeech` presents confirmation prompts; if the engine cannot complete the utterance, the prompt is not considered presented. Only a fresh utterance following presentation can satisfy approval. Generic "yes" requires exactly one active confirmation; ambiguous or early replies are rejected. Voice confirmation is not biometric authentication.

## ADR-05: Durable uncertain-outcome recovery

**Decision.** Persist `PROPOSED`/`AUTHORIZED`/`DISPATCHING` journal records before crossing the effect boundary. A potential dispatch is never retried automatically. After process death, `DISPATCHING`/`VERIFYING` records are reconciled to `OUTCOME_UNCERTAIN` read-only and block an identical effect fingerprint until the user resolves it.

**Verification.** A successful accessibility return value is only an attempted dispatch. Verification requires fresh evidence: exact field text, visible outgoing content with recipient, explicit delivery status, app identity, or observable screen change. Missing evidence yields uncertainty, never fabricated success.

## ADR-06: Usage accounting semantics

**Decision.** Use `BigDecimal` and string-persisted decimal quantities, never binary floating point. Cumulative duration snapshots replace prior cumulative values monotonically and price only positive deltas; duplicate/out-of-order/final repeats are ignored. Per-operation provider response identities deduplicate token and request billing. Cached tokens are subtracted from total input. Invalid cached counts and unknown rates produce unresolved completeness states rather than silent zero cost.

**Catalog.** `PricingCatalogs.published()` stores reviewed model rates with catalog versions `openai-2026-12-25` and `openrouter-2026-12-25`, effective date, review date, and source URL. Previous sessions keep the pricing version stored on each cost entry. Fictional fixture rates live only in tests and are never production pricing.

**Totals.** Calendar totals group priced deltas by observation time in the selected zone; duration chunks split across date boundaries when observation timing permits. Estimates are explicitly labeled and never presented as an official invoice.

## ADR-07: Memory provenance and deletion suppression

**Decision.** Store facts separately from conversation summaries. Every fact has source type, confidence, first/last confirmation UTC dates, and evidence turn/session references. Observations and assistant guesses are not persisted as durable facts. Inferred habits require at least three observations across two sessions and cannot override an explicit statement.

**Suppression.** Logical fact keys are opaque SHA-256 scope keys that never contain the value. Deletion removes the value and creates a suppression boundary over the logical scope and source evidence. Re-extraction from those sources, including paraphrased values, is skipped. A new explicit statement from fresh sources is not persisted silently after a deletion; it requires confirmation. Clearing all memory sets a cutoff and increments extraction generation so old evidence and late jobs are rejected. Transcript deletion removes derived summaries, removes facts supported only by that transcript, and keeps independently supported facts.

**Limitation.** Additional memory-at-rest encryption is deferred to phase 5 and is disclosed in the UI.

## ADR-08: Local VAD and idle suspension disabled by default

**Decision.** Implement `IdleSuspensionPolicy` as disabled by default and a synthetic onset detector for offline evaluation only. Enabling requires evidence from `LV-03` showing no clipping, acceptable reconnect latency, and real savings. Continuous streaming remains the default.

## ADR-09: OpenRouter as an alternative provider

**Decision.** Support OpenAI and OpenRouter as selectable direct providers. The provider choice is stored with the encrypted credential. Validation uses `GET /v1/models` for OpenAI and `GET /api/v1/key` for OpenRouter. Text calls use each provider's Responses API base URL, and GPT-Live sessions connect to the provider-specific WebSocket endpoint. Pricing entries are provider- and model-specific.

**Trade-off.** OpenRouter realtime is an alpha feature, may require explicit account access, and may route requests to other model providers. Validation, voice behavior, and live pricing remain unverified without owner-authorized live checks.

## Build baseline adjustments (documented evidence)

- The container has only JDK 21. All modules use a JDK 21 toolchain with Kotlin and Java bytecode target 17. The plan's JDK 17 baseline could not be provisioned without installing a system toolchain; bytecode compatibility is preserved.
- Lifecycle 2.11.1, Navigation 2.10.2, and OkHttp 5.5.1 were rejected by AAR metadata checks because they require compileSdk 37 and AGP 9.1+, while the available SDK/AGP baseline is compileSdk 36 with AGP 8.13.2. Selected compatible pins: Lifecycle 2.9.4, Navigation 2.9.7, OkHttp 5.3.2. These support compileSdk 36.
- Compose BOM 2025.12.01, Room 2.8.5, DataStore 1.3.0, coroutines 1.10.2, and serialization 1.9.0 compiled and passed tests with the baseline.
