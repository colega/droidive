# DroiDive implementation status

**Last verified:** 2026-12-25 (offline JVM/build/static checks only)
**Current phase:** Phase 4 implementation complete for offline tiers; release verification partially blocked by environment.
**Current task:** P4-06 first-release verification (offline matrix run; emulator/live/physical evidence pending).
**Next actionable:** Owner-authorized LV-01..LV-05 or an emulator/physical-device environment for Tier 2/3 checks. No independent offline implementation task remains in phases 0–4.

## Working commands and last results

| Command | Last result |
|---|---|
| `./gradlew verifyOffline` | PASS — 115 JVM tests, 0 failures |
| `./gradlew :runtime:audio:testDebugUnitTest` | PASS — 7 audio simulation tests |
| `./gradlew :app:assembleDebug` | PASS — `app/build/outputs/apk/debug/app-debug.apk` (36 MB) |
| `./gradlew :app:compileDebugAndroidTestKotlin` | PASS |
| `./gradlew :app:lintDebug` | PASS — 0 errors, 22 informational dependency-version warnings |
| `./gradlew :app:verifyPublicArtifacts` | PASS |
| `./gradlew :testapps:messenger:assembleDebug :testapps:organizer:assembleDebug :testapps:catalog:assembleDebug :testapps:acceptance:assembleDebug` | PASS — 4 helper APKs |
| `./gradlew :app:connectedDebugAndroidTest` | NOT RUN — no emulator binary and no `/dev/kvm` in environment |
| `./gradlew --offline verifyOffline` | NOT RUN after provisioning; dependencies are cached and online verify passed |
| Emulator scenarios (`verifyEmulatorScenarios`) | BLOCKED — no emulator runtime / KVM |
| Live OpenAI checks (`LV-01..LV-05`) | REQUIRES_HUMAN_VALIDATION — no key or spending authorization |
| Physical checks (`DV-01..DV-05`) | REQUIRES_HUMAN_VALIDATION — no hardware |

**Git state:** local commits exist on `master` and `origin` is configured; no push credentials are stored in the repository.

**Passing test counts:** `:core:domain` 28, `:core:protocol` 13, `:runtime:execution` 25, `:runtime:session` 16, `:runtime:memory` 7, `:runtime:openai` 26, `:runtime:audio` 7.

**Debug FLAG diagnostics:** debug-only reports include transcript, activity, bounded sanitized snapshot excerpts, sanitized execution request/response summaries, voice event summaries, dispatch/journal/outcome trace, and provider status. Raw audio, credentials, full provider prompts/envelopes, and raw platform accessibility trees are intentionally excluded.

## Task status

Statuses: VERIFIED means the recorded automated check(s) passed; IMPLEMENTED means production code exists and compiles but a named device/emulator/live check has not run; BLOCKED/REQUIRES_HUMAN_VALIDATION as noted.

| Task | Status | Notes |
|---|---|---|
| P0-01 | IMPLEMENTED | Gradle KTS multi-module project, wrapper, version catalog, Compose shell, build + lint pass. Device launch pending. |
| P0-02 | VERIFIED | Domain IDs, clocks, fake vault/transport/journal, injectable graph, offline aggregate tests pass. |
| P0-03 | VERIFIED | English/public docs, AGENTS, CONTRIBUTING, privacy/testing docs; public-artifact check passes. |
| P0-04 | IMPLEMENTED | Keystore AES-GCM vault with atomic replace/delete/invalidated-ciphertext handling and backup exclusion; instrumented test authored, not run. |
| P0-05 | IMPLEMENTED | Masked credential UI, explicit save/validate/delete, risk disclosure, FLAG_SECURE; Compose test compiled, not run. |
| P0-06 | VERIFIED | Versioned consent DataStore, independent gates, reducer/repository logic covered by domain tests; UI compiled. |
| P0-07 | IMPLEMENTED | Setup navigation, capabilities, service wiring; build/offline/public pass; device flow pending. |
| P1-01 | VERIFIED | Deterministic session reducer tests across all states. |
| P1-02 | IMPLEMENTED | GPT-Live wire codec/transport, fixtures, MockWebServer auth/HTTP tests; live LV-01/02 blocked. |
| P1-03 | IMPLEMENTED | Bounded PCM queues/framer/playback/resampler JVM tests pass; Android engine compiled, device audio pending. |
| P1-04 | IMPLEMENTED | Foreground microphone service, notification Stop, non-sticky lifecycle; device/DV-01 pending. |
| P1-05 | IMPLEMENTED | Communication device selection/callbacks, focus/call handling, route privacy; DV-02/03 pending. |
| P1-06 | VERIFIED | Voice event processor simulated interruption/cancel/delegation/capability tests pass. |
| P1-07 | IMPLEMENTED | Reconnect planner/jitter/budget/context tests pass; actual process-death/network device run pending. |
| P1-08 | VERIFIED | Idle/VAD policy disabled by default, synthetic onset tests and decision record present; LV-03 pending. |
| P1-09 | IMPLEMENTED | Room v1 schema, transcript assembler, FTS, partial/final persistence; migration test authored, not run. |
| P1-10 | IMPLEMENTED | Search/list/detail/delete UI compiled; Compose test authored, not run. |
| P1-11 | VERIFIED | Cost ledger fixture yields exact `$0.2465`; dedupe/cache/unknown-rate/boundary tests pass. |
| P1-12 | IMPLEMENTED | Running/category/totals wiring and UI compiled; ledger totals verified; device pending. |
| P1-13 | IMPLEMENTED | Conversation milestone integrated; offline tests pass; live/device evidence pending. |
| P2-01 | IMPLEMENTED | Accessibility service registration/disclosure/capability gates compiled; device AT-20 blocked. |
| P2-02 | IMPLEMENTED | On-demand window/node collection with limits/generation compiled; emulator trees pending. |
| P2-03 | VERIFIED | Deterministic compaction, redaction, hostile-text, limits, JSON tests pass. |
| P2-04 | IMPLEMENTED | Execution-agent inspection and sanitized snapshot outbound integration compiled; emulator pending. |
| P2-05 | IMPLEMENTED | Four helper APKs build; development benchmark test passes (p95 0.84 ms, 6,144 bytes, 100% control retention); emulator benchmark pending. |
| P2-06 | IMPLEMENTED | Read-only milestone integrated; emulator validation blocked. |
| P3-01 | VERIFIED | Strict proposal parser rejects unknown fields, `approved`, unsupported tools/args/oversize. |
| P3-02 | VERIFIED | Risk precedence, scope, prohibition, ambiguity, single-use binding invalidation tests pass. |
| P3-03 | IMPLEMENTED | Generic semantic locate/tap/type/scroll/Home/Back executor compiled; emulator E2E pending. |
| P3-04 | IMPLEMENTED | Launcher-mediated Home + semantic launcher entry opening compiled; emulator AT-30 pending. |
| P3-05 | VERIFIED | Task reducer/preflight/stale-reference/cancellation-boundary tests pass. |
| P3-06 | IMPLEMENTED | Durable journal/verification/recovery JVM tests pass; Room v3/v4 migration test authored, not run. |
| P3-07 | IMPLEMENTED | Exact local approval prompt, TTS presenter, binding, expiry, ambiguity tests pass; physical TTS/echo pending. |
| P3-08 | VERIFIED | Progress, speech-onset inhibition, correction/cancel, late-result discard, deferral simulation tests pass. |
| P3-09 | VERIFIED | Process-death reconciliation blocks duplicate sensitive retry in JVM; Room durability test authored, not run. |
| P3-10 | IMPLEMENTED | Simulated messaging branches and unfamiliar interface pass JVM; emulator acceptance pending. |
| P4-01 | IMPLEMENTED | Room v4 schema/evidence/suppression/meta, parser tests pass; Room compilation verified; migration run pending. |
| P4-02 | IMPLEMENTED | Extraction/learning tests pass; session-end extraction wiring compiled; live extraction unverified. |
| P4-03 | VERIFIED | Bounded retrieval, explicit-over-inference, conflict, correction tests pass. |
| P4-04 | IMPLEMENTED | Deletion/suppression/clear/summary removal tests pass; Memory UI compiled; device tests pending. |
| P4-05 | IMPLEMENTED | Advisory memory wired and shown not to authorize; cross-session E2E pending. |
| P4-06 | IMPLEMENTED | Offline matrix executed; emulator/live/physical checks remain outstanding. |
| G-01 | VERIFIED | Source/fixture/manifest/dependency scope review and `verifyPublicArtifacts` pass. |
| G-02 | IMPLEMENTED | Gradle aggregates + CI workflow defined; emulator apparatus blocked by environment. |

## Requirement coverage (R01–R40)

| Req | Status | Evidence / gap |
|---|---|---|
| R01 | IMPLEMENTED | Native Kotlin/Compose/Gradle project builds; API 31/36 launch unverified. |
| R02 | VERIFIED | Injectable module boundaries; reproducible offline tests. |
| R03 | VERIFIED | English review checklist and public-artifact scan; user content preserved verbatim in fixture tests. |
| R04 | VERIFIED | No secrets/license/publication config; `verifyPublicArtifacts` passes. |
| R05 | IMPLEMENTED | Direct OpenAI BYOK adapters; live provider blocked. |
| R06 | IMPLEMENTED | Keystore vault, local validation tests, UI; device vault test not run. |
| R07 | VERIFIED | Versioned acceptance and independent gates covered by domain tests. |
| R08 | IMPLEMENTED | Manual start/stop reducer and service; device capture release pending. |
| R09 | IMPLEMENTED | FGS microphone service/notification/permissions compiled; DV-01 pending. |
| R10 | IMPLEMENTED | Duplex simulation tests pass; physical Bluetooth/focus/call checks pending. |
| R11 | IMPLEMENTED | GPT-Live candidate baseline + fixtures; LV-01/02 blocked; fallback not implemented pending evidence. |
| R12 | IMPLEMENTED | Reconnect/stop/late-result tests pass; device process-death/network pending. |
| R13 | VERIFIED | Policy disabled by default + synthetic onset/decision record; LV-03 pending. |
| R14 | IMPLEMENTED | Transcript assembler verified; Room persistence/FTS compiled, migration run pending. |
| R15 | IMPLEMENTED | Deletion flow preserves disclosed cost choice and memory invalidation; device pending. |
| R16 | VERIFIED | Versioned BigDecimal ledger, running/daily/monthly/all-time totals verified. |
| R17 | VERIFIED | Cumulative/per-response/cache/missing-rate fixture tests pass. |
| R18 | IMPLEMENTED | Read-only collector/service compiled; emulator AT-20/21 pending. |
| R19 | VERIFIED | Sanitized compact hierarchical JSON tests pass. |
| R20 | IMPLEMENTED | On-demand snapshot execution-agent flow compiled; emulator AT-24 pending. |
| R21 | IMPLEMENTED | Development benchmark metrics recorded; emulator/LV-05 pending. |
| R22 | VERIFIED | Separate execution agent/adapter and client authorization verified. |
| R23 | IMPLEMENTED | Generic executor compiled; synthetic emulator AT-28/29 pending. |
| R24 | IMPLEMENTED | Launcher-mediated opening compiled; emulator AT-30 pending. |
| R25 | VERIFIED | Observe/decide/authorize/act/verify engine scenarios pass. |
| R26 | VERIFIED | Stale reference/preflight tests pass. |
| R27 | VERIFIED | Risk classes and scope enforcement tests pass. |
| R28 | VERIFIED | Context-bound verbal approval logic tests pass; physical TTS pending. |
| R29 | VERIFIED | Screen content untrusted, parser/policy tests pass. |
| R30 | VERIFIED | Supervision/correction/cancel/defer simulations pass. |
| R31 | VERIFIED | Durable journal/uncertainty/no-blind-retry tests pass; Room run pending. |
| R32 | IMPLEMENTED | Messaging branches + unfamiliar simulation pass; emulator unseen UI pending. |
| R33 | IMPLEMENTED | Summary/facts/habits/relationships implemented and tested; live extraction unverified. |
| R34 | VERIFIED | Provenance, dates, explicit/inference/conflict tests pass. |
| R35 | IMPLEMENTED | Retrieval/correction/delete/suppression logic verified; Room/UI device pending. |
| R36 | VERIFIED | Memory advisory cannot authorize sensitive effect test passes. |
| R37 | IMPLEMENTED | Offline default tests + four helper APKs; emulator unseen acceptance blocked. |
| R38 | VERIFIED | Safe deferral test has no mutation and no automatic resume. |
| R39 | VERIFIED | Phase capability gating denies control; read-only snapshot boundary tests pass. |
| R40 | VERIFIED | Manifest/dependency/scope review and public check pass; no phases 5/6. |

## Acceptance-test coverage (AT-01–AT-49)

| Test | Status | Evidence / gap |
|---|---|---|
| AT-01 | IMPLEMENTED | APK builds; launch on API 31/36 not run. |
| AT-02 | VERIFIED | `verifyOffline`; no credential/OpenAI traffic. |
| AT-03 | VERIFIED | Docs/UI/fixtures review; public check. |
| AT-04 | VERIFIED | `verifyPublicArtifacts`; synthetic fixtures only. |
| AT-05 | IMPLEMENTED | Local validation tests + UI compile; instrumented UI/vault run pending. |
| AT-06 | IMPLEMENTED | Vault code/backup rules + instrumented test authored; device run pending. |
| AT-07 | VERIFIED | Consent/gate domain tests; UI compiled. |
| AT-08 | VERIFIED | Reducer start/stop/capture-permission simulation; DV-01 pending. |
| AT-09 | IMPLEMENTED | Service/permission logic compiled; device denial/background run pending. |
| AT-10 | VERIFIED | Session/audio simulation interruption/focus/route tests; DV-02/03 pending. |
| AT-11 | VERIFIED | GPT-Live wire fixtures and capability denial tests. |
| AT-12 | VERIFIED | Reconnect/stop/late-result simulation; DV-04 pending. |
| AT-13 | VERIFIED | Default-disabled idle policy + synthetic onset tests. |
| AT-14 | VERIFIED | Transcript assembler tests. |
| AT-15 | IMPLEMENTED | History UI/test compile; device run pending. |
| AT-16 | IMPLEMENTED | Deletion logic/UI; Room/device run pending. |
| AT-17 | VERIFIED | Exact `$0.2465` fixture. |
| AT-18 | VERIFIED | Boundary/timezone/reconnect ledger tests. |
| AT-19 | VERIFIED | Unknown price/cache/duplicate/partial tests. |
| AT-20 | IMPLEMENTED | Service/permission gates compiled; device AT-20 pending. |
| AT-21 | IMPLEMENTED | Collector code compiled; emulator window scenarios pending. |
| AT-22 | VERIFIED | Compaction/limits tests. |
| AT-23 | VERIFIED | Redaction/hostile-text tests. |
| AT-24 | IMPLEMENTED | On-demand flow compiled; emulator upload-scope test pending. |
| AT-25 | IMPLEMENTED | JVM benchmark passes targets; emulator/unseen benchmark pending. |
| AT-26 | VERIFIED | Strict proposal parser tests. |
| AT-27 | VERIFIED | Risk precedence tests. |
| AT-28 | IMPLEMENTED | Executor compiled; emulator synthetic app test pending. |
| AT-29 | VERIFIED | Policy rejects missing/disabled/noneditable/ambiguous actions. |
| AT-30 | IMPLEMENTED | Launcher code compiled; emulator duplicate/inaccessible launcher pending. |
| AT-31 | VERIFIED | Multistep task scenario test. |
| AT-32 | VERIFIED | True-click-no-change tests. |
| AT-33 | VERIFIED | Stale target/recipient/window change tests. |
| AT-34 | VERIFIED | Approval binding invalidation tests. |
| AT-35 | VERIFIED | Early/expired/ambiguous/replay approval tests. |
| AT-36 | VERIFIED | Hostile screen text cannot authorize. |
| AT-37 | VERIFIED | Speech-onset interruption tests. |
| AT-38 | VERIFIED | Cancel before/after persistence/verification tests + 1,000 interleavings. |
| AT-39 | VERIFIED | Fault boundaries/process-death tests; Room restart run pending. |
| AT-40 | VERIFIED | Disconnect-after-click evidence variants test. |
| AT-41 | VERIFIED | Messaging branches simulated; emulator run pending. |
| AT-42 | IMPLEMENTED | Unfamiliar semantic simulation passes; emulator unseen APK frozen test pending. |
| AT-43 | VERIFIED | Provenance/extraction tests. |
| AT-44 | VERIFIED | Conflict/inference/override tests. |
| AT-45 | IMPLEMENTED | Retrieval/correction tests pass; UI/device run pending. |
| AT-46 | IMPLEMENTED | Suppression/cutoff tests pass; Room restart/late-job device run pending. |
| AT-47 | VERIFIED | Memory cannot authorize approval test. |
| AT-48 | VERIFIED | Deferral test, no mutation/auto-resume. |
| AT-49 | VERIFIED | Scope/dependency/public-artifact review. |

## Live, emulator, and physical checks

| Check | Status |
|---|---|
| Tier 2 instrumentation (`connectedDebugAndroidTest`) | BLOCKED — no emulator binary and no `/dev/kvm`; tests compile |
| Tier 3 emulator scenarios (`verifyEmulatorScenarios`) | BLOCKED — same environment limitation |
| LV-01..LV-05 | REQUIRES_HUMAN_VALIDATION — owner credential and spending authorization required; no paid calls made |
| DV-01..DV-05 | REQUIRES_HUMAN_VALIDATION — physical Android 12+ device, Bluetooth hardware, and human tester required |

## Deviations and architecture decisions

Details in `docs/architecture/decisions.md`.

- Owner-requested addition: OpenAI remains the default, and OpenRouter is selectable as an alternative direct provider for GPT-Live voice, Responses API execution, memory extraction, and credential validation. Provider choice is stored with the encrypted key; OpenRouter realtime is an alpha endpoint and remains unverified live.

- JDK 21 toolchain with bytecode target 17, because only JDK 21 is installed in the environment.
- Lifecycle 2.9.4, Navigation 2.9.7, OkHttp 5.3.2 pinned because newer releases require compileSdk 37 / AGP 9.1+, while available SDK is 36 / AGP 8.13.2.
- GPT-Live 1.2 wire baseline implemented as a candidate; `session.context.update` and provider interruption support must be confirmed by LV-01. Interruption suppresses obsolete output locally until the next user turn.
- Fallback voice transports are not implemented until live evidence shows the first candidate fails a required criterion.
- VS Code/IDE files, Gradle dependency verification locks, and extra system toolchains were not added.

## Known limitations

- Limited emulator execution of Android framework components; Keystore, Compose UI, AudioRecord/AudioTrack, foreground services, AccessibilityService, and the floating overlay ran live, while Room migrations, TTS, and physical-device checks remain unexecuted.
- No live OpenAI entitlement, voice protocol, interruption, usage-breakdown, reasoning-model, or extraction validation. A basic GPT-Live session start/stop was verified on 2026-12-25 against the owner's account; audio round-trip and the remaining live checks are still unvalidated. Emulator microphone input measured silence (-77 dB) during debugging; the Conversation screen exposes live capture/playback levels and activity to diagnose this.
- OpenRouter realtime alpha access, routing, and live pricing have not been validated.
- Memory extraction runs when a session ends while the app process is alive; there is no durable pending-extraction job across process termination. Completed extractions are not duplicated.
- Additional memory encryption at rest is deferred to phase 5 and disclosed. Persistent memory is opt-in (disabled by default).
- Gradle dependency lockfiles and checksum verification metadata are not generated; dependency versions are pinned in `gradle/libs.versions.toml`.
- Provider-specific wire contracts and pricing must be rechecked before any release; reviewed catalog versions are `openai-2026-12-25` and `openrouter-2026-12-25`. GPT-Live primary WebSocket schema was corrected after live debugging on 2026-12-25.
- Git author identity and remote are configured locally; commits are local and pushed to the configured origin only when requested.
