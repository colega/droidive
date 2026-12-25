# Verification guide

## Tiers

| Tier | Environment | Credentials | Provider traffic | Current status |
|---|---|---|---|---|
| 1 | JVM unit and deterministic simulation tests | None | None | Passed |
| 2 | Android instrumentation (Keystore, Room migrations, Compose) | None | None | Test sources compile; not executed (no device/emulator runtime) |
| 3 | Emulator with helper applications | None | None | Blocked: no emulator binary and no `/dev/kvm` |
| 4 | Owner-operated live provider evaluation | Owner's key | Authorized only | Not performed; requires explicit owner authorization and budget |
| 5 | Physical Android device | None for offline checks | None | Not performed; requires hardware |

## Executed commands and results

Run on the repository state documented in `IMPLEMENTATION_STATUS.md`:

| Command | Result |
|---|---|
| `./gradlew :app:assembleDebug` | PASS — APK at `app/build/outputs/apk/debug/app-debug.apk` |
| `./gradlew verifyOffline` | PASS — 89 JVM tests across domain, protocol, execution, memory, session, OpenAI adapters |
| `./gradlew :runtime:audio:testDebugUnitTest` | PASS — 6 audio simulation tests |
| `./gradlew :runtime:session:test` | PASS — includes idle-suspension and reconnect tests (14 tests total) |
| `./gradlew :app:lintDebug` | PASS — 0 errors; 22 informational version-availability warnings |
| `./gradlew :app:compileDebugAndroidTestKotlin` | PASS — instrumented tests compile |
| `./gradlew :app:verifyPublicArtifacts` | PASS — no secret/forbidden-scope markers found |
| `./gradlew :testapps:messenger:assembleDebug :testapps:organizer:assembleDebug :testapps:catalog:assembleDebug :testapps:acceptance:assembleDebug` | PASS — four synthetic helper APKs build |

The exact JVM test count is verified from JUnit XML reports: domain 27, protocol 12, execution 15, session 13, memory 7, OpenAI 10, audio 6 (90 total, 0 failures).

## Offline test inventory

### Domain (`core/domain`)

- `SessionReducerTest`: manual start only, no capture outside active ownership, stop priority from every non-idle state, speech-onset interruption flush and approval invalidation, reconnect schedule and exhaustion, temporary/permanent audio loss, private route change flush.
- `PolicyTest`: mandatory risk precedence over model labels, drafting scope cannot send, hostile text cannot authorize, credential/permission/security prohibition, single-use context-bound approvals with every binding invalidation, expiry, speech-validation rules (early, ambiguous, expired, wrong turn), independent consent/permission/action gates, local credential validation.
- `CostLedgerTest`: fictional fixture produces exactly `$0.2465`; duplicate/out-of-order/final cumulative and duplicate per-response usage ignored; reconnections billed separately; unknown rates, invalid cache counts, and provisional usage visible; daily/monthly/timezone boundary totals without double counting; published catalog has no fabricated memory request rate.
- `TranscriptAssemblerTest`: repeated words preserved, duplicate event identity rejected, interrupted output, missing final events, gap markers, foreign sessions ignored.

### Protocol (`core/protocol`)

- `SnapshotSanitizerTest`: structural compaction, duplicate control labels preserved, disabled state preserved, unlabeled interactive controls preserved, protected password/OTP/own-editable values never emitted, hostile instruction text preserved only as data, deterministic JSON round trip, node/time/size limits mark incomplete, `locate` refuses incomplete snapshots.
- `ToolContractsTest`: strict proposal schema, unknown fields including `approved` rejected, multiple proposals rejected, unsupported tools/args/bounds rejected, oversized/malformed rejected.
- `MemoryContractsTest`: valid provenance/evidence parsing, guesses/missing evidence/confidence bounds/unknown fields/oversized payloads rejected.
- `PerceptionBenchmarkTest`: 60 synthetic snapshots with 32 actionable controls. Observed on the development host: median 0.18 ms, p95 0.84 ms, p95 serialized size 6,144 bytes, estimated tokens 1,536, 100% actionable-control retention. Assertions enforce initial targets (p95 ≤ 250 ms, ≤ 64 KiB, ≤ 8,000 token estimate).

### Execution (`runtime/execution`)

- `TaskCoordinatorTest`: complete draft-then-send messaging scenario with exact prompt and verified sent evidence; draft-only scope cannot send; recipient/content change after approval prevents dispatch; stale reference at same position never remapped; duplicate candidates require clarification; true click without change never verifies success; disconnect after click under success/pending/failure/unavailable evidence with exactly one dispatch; cancellation at pre-dispatch boundaries; cancellation during verification reports already-attempted effect honestly; 1,000 deterministic cancellation interleavings across every task boundary; process death after durable `DISPATCHING` reconciles to uncertain and blocks duplicate sensitive retry; memory advisory cannot authorize; ambiguous approval rejected; deferral has no mutation; unfamiliar interface uses generic semantics only.
- `OutcomeVerifier` logic is exercised through the coordinator scenarios (exact field text, outgoing message with sent/pending/failed/unavailable evidence, delivery status, screen change, application identity).

### Session (`runtime:session`)

- `VoiceSessionProcessorTest`: barge-in flushes playback and drops obsolete audio, stop command cancels task and discards obsolete result while retaining usage, phase-1 `NONE` capability denies external control, stop-listening ends session, cumulative usage becomes reconciled cost, reconnection discards old-connection events, fatal/recoverable provider errors, delegation correlates with ordered user turn.
- `ReconnectPlannerTest`: bounded retry schedule, budget exhaustion, jitter, non-retryable auth/model failures, bounded reconnect context with gap marker and no approval tokens.
- `IdleSuspensionPolicyTest`: disabled by default, never suspends with pending work, synthetic onset detector.

### Memory (`runtime:memory`)

- `MemoryManagerTest`: explicit facts/summaries with provenance; bounded relevant retrieval; inferred habits require three observations across two sessions; observations rejected; explicit overrides inference; conflicting statements/corrections supersede; deletion suppresses paraphrase, late jobs, and silent re-learning; transcript deletion removes derived summaries and facts supported only by it while preserving independently supported facts; clear-all cutoff; evidence must be finalized user turns.

### OpenAI adapters (`runtime:openai`)

- `GptLiveProtocolTest`: versioned JSONL wire fixture normalization, transcript/delta/audio/delegation/usage/closure, thinking text not leaked, malformed/unknown/Realtime event names become protocol errors, client message shapes, no network without credential.
- `OpenAiAdaptersTest`: MockWebServer loopback tests for credential validation status classification and Authorization header, Responses API structured output and usage parsing, sanitized failure categories, execution-agent action parsing and usage recording into the cost ledger, extra `approved` property rejected, oversized snapshot refused before network, memory-extraction usage category.

### Audio (`runtime:audio`)

- `AudioBuffersTest`: 20 ms frame configuration, bounded queue drop-oldest behavior, framer residual bounds, playback congestion expiry and reporting, streaming resampler, interruption clearing queued obsolete playback.

## Credential-free guarantees and network isolation

- Default JVM tests construct no real OpenAI client except adapter tests pointed at loopback `MockWebServer` or a null credential provider that fails before dialing.
- No test reads an API key from the environment.
- Fixtures under `verification/fixtures/` contain synthetic content only.
- `verifyOffline` is a Gradle aggregate over actual module test tasks, not a script that prints success.

## Instrumentation tests (authored, not executed here)

- `CredentialVaultInstrumentedTest`: encrypted storage round trip, no plaintext on disk, replacement, deletion, corrupt ciphertext handling.
- `DatabaseMigrationInstrumentedTest`: raw v1 and v3 databases migrate through v4 preserving transcripts, FTS search, and unresolved `DISPATCHING` journal records.
- `UiScreensInstrumentedTest`: Compose tests for setup notice/credential/capability controls, conversation lifecycle/prompts, history list/cost totals, memory provenance/clear controls.

To run on a configured device or emulator:

```bash
./gradlew :app:connectedDebugAndroidTest
```

## Emulator scenarios (blocked in this environment)

The environment has the Android 36 ARM64 system image and build tools, but no emulator binary and no `/dev/kvm`. Do not claim emulator scenarios passed.

Provisioning checklist when an emulator is available:

1. Create clean API 31 and API 36 images (plus optional 33/34/35).
2. Install `app-debug.apk` and all four `testapps/*` APKs.
3. Manually enable the DroiDive accessibility service through Android settings; do not bypass restricted settings.
4. Grant test permissions through supported instrumentation/`adb` provisioning.
5. Verify helper-app test states through instrumentation only; production code must interact solely through accessibility.
6. Run messaging branches, unfamiliar acceptance UI, cancellation/process-death scenarios, and record results separately from JVM simulations.

## Debug FLAG button (debuggable builds only)

The Conversation screen exposes a `FLAG` button only when the APK is debuggable. Pressing it requests session stop, waits for cleanup, and writes a bounded debug report to the app's private `files/debug_flags/flag-<timestamp>.txt` plus `latest.txt`. The report includes session state, provider configuration, audio capture/playback counters and levels, credential status without the key, the current transcript, and the recent live activity log; it excludes raw audio, accessibility snapshots, and credentials. Read the latest report from ADB with:

```bash
adb shell run-as dev.droidive.app cat files/debug_flags/latest.txt
```

## Optional owner-authorized live checks

Never run automatically. Require explicit owner authorization, a personally supplied key, a declared spend ceiling, and synthetic content.

- `LV-01`: authenticate and establish a GPT-Live 1.2 WebSocket session; record resolved model, startup latency, supported events, exact context-update and interruption contracts.
- `LV-02`: 30 synthetic conversational turns with interruptions and delayed fake delegation.
- `LV-03`: compare continuous streaming, standby, and idle reconnection; decide whether to enable `IdleSuspensionPolicy`.
- `LV-04`: compare normalized usage ledger against account-side billing evidence; document unresolved differences.
- `LV-05`: evaluate execution models on unfamiliar synthetic interfaces and the required scenario.

## Physical-device checks (require hardware and human tester)

- `DV-01`: visible start, background/lock, notification Stop, notification denial, microphone release.
- `DV-02`: speaker, earpiece, wired, Bluetooth communication headset, headset removal, privacy-safe fallback.
- `DV-03`: barge-in, competing media, incoming call, resume behavior.
- `DV-04`: connectivity loss, network switch, permission revoke, process kill, manual restart.
- `DV-05`: extended session battery/thermal/capture stability/memory growth.

These remain `REQUIRES_HUMAN_VALIDATION` and are not claimed as verified.
