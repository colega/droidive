# AGENTS.md

Durable conventions for coding agents working on DroiDive.

## Resume procedure

1. Read `IMPLEMENTATION_STATUS.md` first. It is the continuation checkpoint.
2. Read the relevant sections of `IMPLEMENTATION_PLAN.md` before changing scope or safety behavior.
3. Inspect `git status` and preserve unrelated user work.
4. Pick the earliest incomplete or blocked-without-prerequisite task, implement one coherent increment, verify it, update `IMPLEMENTATION_STATUS.md`, and commit locally.

Do not rewrite `IMPLEMENTATION_PLAN.md` to mark work complete or reduce scope.

## Project language and naming

- All project-defined source code, identifiers, file names, UI strings, accessibility labels, prompts, tool descriptions, schemas, tests, fixtures, docs, errors, logs, commits, and release notes are in English.
- Preserve user-provided content and observed third-party content verbatim. Never translate a contact name, transcript, message, or observed label as a language rule.
- Spell the product exactly **DroiDive**. Lowercase `droidive` is allowed only for package, module, and technical identifiers.
- Use synthetic data in every fixture, test, example, and documentation snippet.

## Architecture boundaries

- `:core:domain` — pure domain models, ports, reducers, policy, pricing, transcript assembly. No Android UI, Room, or network.
- `:core:protocol` — strict wire-neutral contracts, snapshot sanitization/compaction, proposal and extraction parsers. No provider-specific Android code.
- `:core:testing` — deterministic fakes, virtual clock, simulated transport. Never referenced by production graphs.
- `:core:security` — Keystore credential vault and secret-safe storage.
- `:core:storage` — Room schema v4, migrations, DataStore consent, repositories.
- `:runtime:audio` — Android audio engine and pure bounded PCM queues, framer, playback queue, resampler.
- `:runtime:openai` — direct OpenAI and OpenRouter adapters: GPT-Live codec/transport, credential validation, Responses API client, execution-agent adapter, memory-extraction client. Provider wire names stay here.
- `:runtime:perception` — AccessibilityService, on-demand collector, generic accessibility action executor.
- `:runtime:execution` — client-owned task coordinator, policy evaluation, preflight, journaling, verification, recovery.
- `:runtime:memory` — extraction application, retrieval, conflict handling, correction, deletion/suppression.
- `:runtime:session` — normalized voice-event processing, interruption/cancellation, delegation correlation, reconnect planning, idle policy.
- `:feature:*` — Compose presentation modules. Must not contain provider wire formats or direct Android accessibility code.
- `:app` — composition root, foreground service, session runtime, navigation, ViewModels.
- `:testapps:*` — independent synthetic fixture APKs. They must never import DroiDive production code.

Use constructor injection and explicit ports. Avoid unnecessary abstraction or new frameworks.

## Safety and privacy invariants

These are enforced in client code and must never be weakened to satisfy a test or demonstration:

1. Only an explicit user start creates a session. Microphone capture is active only during an actively owned session.
2. The Android client owns authorization. Voice models, execution models, screen content, and memory never authorize an action.
3. Every mutation passes client risk classification, scope enforcement, and fresh preflight immediately before dispatch.
4. Sensitive and unknown effects require fresh, exact, context-bound verbal approval. Approval is single-use, expires, is bound to the current screen/target/effect/revision/generation, and is never serialized or sent to a model.
5. Cancellation has priority over new dispatch. Late results from obsolete revisions and connections are discarded, while separately billable usage is retained.
6. A durable `DISPATCHING` record is persisted before crossing the effect boundary. Potentially applied actions are never blindly retried; missing evidence yields `OUTCOME_UNCERTAIN`.
7. A true accessibility API return value is not proof of success. Verification requires post-action evidence.
8. Protected values never leave the sanitizer. Snapshot limits and incompleteness must be explicit.
9. Deleting memory must suppress historical re-extraction and late pending extraction results. Corrections supersede older values without resurrecting deleted content.
10. No raw audio, complete accessibility trees, provider prompts/envelopes, or credentials are persisted.

## Build and verification

```bash
./gradlew :app:assembleDebug
./gradlew verifyOffline
./gradlew :runtime:audio:testDebugUnitTest
./gradlew :app:lintDebug
./gradlew :app:verifyPublicArtifacts
./gradlew :app:compileDebugAndroidTestKotlin
./gradlew :testapps:messenger:assembleDebug :testapps:organizer:assembleDebug :testapps:catalog:assembleDebug :testapps:acceptance:assembleDebug
```

- `verifyOffline` is the credential-free JVM aggregate task. It must never require an API key or contact a provider.
- Instrumented tests require `./gradlew :app:connectedDebugAndroidTest` on a prepared device/emulator. Provision helper APKs and enable accessibility manually; do not bypass restricted settings.
- Live provider checks (`LV-01..LV-05`) and physical checks (`DV-01..DV-05`) require explicit owner authorization and are never part of automatic tests.
- The environment currently uses a JDK 21 toolchain targeting JVM bytecode 17. Do not switch to JDK 17 toolchain without confirming the toolchain is installed.
- Memory is constrained in the development container; Gradle runs with `-Xmx1536m` and `parallel=false`. Avoid increasing unless the environment supports it.

## Commit conventions

- Use English Conventional Commit messages with a concise task reference, for example `feat(execution): enforce context-bound action authorization [P3-02]`.
- Commit only implementation work belonging to the increment. Do not commit build outputs, caches, credentials, local configuration, or unrelated files.
- Never push, rewrite history, force-push, delete unrelated branches, create release tags, or publish. Do not add a license without owner authorization.
- Include a short body for consequential safety or architecture changes describing what changed and why. Do not claim verification that did not run.

## Current constraints to preserve

- Phases 5 and 6 remain excluded; do not add dormant fixtures or permissions for them.
- Do not add a project backend/proxy, iOS, wake-word/Bluetooth-button activation, private Android APIs, root, or app-specific automation.
- Telegram appears only as an example in synthetic scenarios and documentation, never as a production integration.
- No credential or paid provider call is needed to run the default verification path.
