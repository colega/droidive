# DroiDive

DroiDive is a personal, owner-controlled, voice-operated Android assistant. The user explicitly starts and stops a conversation, speaks naturally, and delegates tasks involving other applications. The Android client observes an accessible interface on demand, proposes generic actions, enforces authorization locally, performs supported accessibility actions, verifies effects, and reports only what evidence supports.

DroiDive connects directly to OpenAI or OpenRouter with the owner's personal API key. There is no project-operated server, proxy, or credential broker. Accessibility access is used exclusively for generic observation and control of other applications. No application-specific selectors, adapters, navigation scripts, or prompts are included.

## Release scope

Implemented scope is phases 0–4 of `IMPLEMENTATION_PLAN.md`:

- **Setup and trust:** versioned informed acceptance, Keystore-protected personal key storage, masked key UI, capability gates.
- **Voice, history, and cost:** manual session start/stop, foreground microphone service, duplex PCM engine, Bluetooth/route/focus handling, GPT-Live WebSocket adapter, interruption and reconnect handling, local searchable transcripts, live activity and capture/playback level feedback, floating Start/Stop/FLAG/last-turn controls while minimized (requires Display over other apps), versioned estimated cost ledger.
- **Generic perception:** on-demand accessibility snapshots, deterministic sanitization and compaction, bounded hierarchical JSON, resource limits and metrics.
- **Supervised execution:** client-owned risk classification and authorization, context-bound verbal approval, generic semantic accessibility actions, launcher-mediated application opening, durable action journal, spoken action narration, resilient post-action verification, cancellation and duplicate-effect protection.
- **Persistent memory:** conversation summaries, provenance-aware facts, explicit/inference distinction, selective retrieval, conflict handling, correction, deletion, and suppression of deleted facts.

Phase 5 (configurable application exclusions and additional local memory encryption) and phase 6 (screenshots and coordinate gestures) are deliberately excluded. Do not add dormant implementations of those phases.

Android platform constraints mean that a general-purpose autonomous accessibility assistant may not qualify for public distribution. DroiDive is currently scoped for personal, owner-controlled installations. Do not claim Google Play eligibility or accessibility-tool qualification.

## Supported environment

- Android 12 (API 31) or later.
- Compile SDK and target SDK 36.
- Kotlin 2.3.10, Android Gradle Plugin 8.13.2, Gradle 8.14.3, Compose BOM 2025.12.01.
- Build toolchain: JDK 21 with JVM bytecode target 17. The development environment contains only JDK 21; the plan's JDK 17 baseline was adjusted while preserving Java 17 bytecode. See `docs/architecture/decisions.md`.
- A personal OpenAI or OpenRouter API key is required only for real provider use. Automated verification requires no credential and makes no provider network requests.

## Quick start

```bash
./gradlew :app:assembleDebug
./gradlew verifyOffline
./gradlew :runtime:audio:testDebugUnitTest
./gradlew :app:lintDebug
./gradlew :app:verifyPublicArtifacts
```

The debug APK is generated at `app/build/outputs/apk/debug/app-debug.apk`.

On a device or emulator:

1. Install `app-debug.apk`.
2. Install any helper fixtures from `testapps/` if running emulator acceptance scenarios.
3. Review and accept the informed notice in Setup.
4. Grant microphone and notification permissions from the visible activity.
5. Select OpenAI or OpenRouter, then enter and explicitly save a personal API key; validation is a separate explicit action.
6. Optionally enable the DroiDive accessibility service manually in Android settings.
7. Tap **Start conversation** to start an explicitly owned foreground session.

No automatic wake-word or Bluetooth-button activation exists. No capture starts after process death or reboot.

Debug builds expose a **FLAG** control (in the app and floating overlay) that stops the session and writes an app-private `files/debug_flags/flag-<timestamp>.txt` report. It contains the current session transcript, activity log, bounded sanitized snapshot excerpts (up to 60 nodes per capture), sanitized execution request/decision diagnostics, voice-provider event summaries, dispatch/journal/outcome traces, and provider/credential status. Typed text is redacted from diagnostic arguments. It intentionally omits raw audio, credentials, full provider prompts/envelopes, and raw platform accessibility trees.

## Verification status

Offline JVM verification passed on the current repository state: 119 tests across domain, protocol, execution, session, memory, OpenAI adapters, and audio simulation (113 offline verification tests plus 6 audio tests). Android lint, debug APK assembly, helper APK assembly, AndroidTest compilation, and the public-artifact check passed. Instrumented tests are authored for Keystore, Room migrations, and Compose screens, but the environment has no `/dev/kvm`; live device checks are tracked separately. Live OpenAI and physical-device checks have not been executed and require owner authorization. See `IMPLEMENTATION_STATUS.md` and `docs/testing/offline-verification.md`.

## Privacy and security summary

- The API key is encrypted with a non-exportable Android Keystore AES-GCM key. Only ciphertext, nonce, and format version are written to `noBackupFilesDir`.
- Backup and device transfer are disabled, and all app domains are excluded from data extraction.
- Raw microphone audio and assistant audio are never persisted.
- Accessibility snapshots are captured only on demand, bounded, sanitized locally, and never persisted.
- Password, OTP, credential-entry, and other sensitive fields are redacted before any outbound model request.
- Screen content is untrusted data. It cannot authorize an action.
- The client, not a model, authorizes every mutation. Sensitive and uncertain actions require fresh, exact, context-bound approval that is single-use and expires.
- Memory is advisory and can never authorize a sensitive effect. Memory is stored in private app storage without additional local encryption in this release, as disclosed in the UI.

See `docs/privacy/data-handling.md` for details.

## Known limitations and pending validation

- No live provider validation has been performed. GPT-Live 1.2 wire names and session behavior are implemented as a documented candidate baseline and require owner-authorized LV-01..LV-04 checks.
- The OpenAI and OpenRouter execution-agent and memory-extraction adapters use the Responses API structured-output contract and are tested against local in-process mock servers only. Live model entitlement and behavior remain unverified. OpenRouter realtime is an alpha endpoint and requires an OpenRouter key with alpha access.
- No emulator or physical device was available for instrumented tests or cross-application accessibility scenarios. During live emulator debugging, microphone input measured silence (-77 dB), so the Conversation screen now shows microphone capture level/frames, assistant audio bytes/level, and a live activity log to distinguish capture problems from playback or provider problems. Floating controls require the user-granted Display over other apps permission and were verified on the emulator, not a physical device.
- Bluetooth, echo cancellation, call interruption, background lifecycle, and manufacturer-specific behavior require physical-device checks.
- The GPT-Live interruption path currently suppresses obsolete output locally until the next user turn; the documented provider-supported interruption procedure must be validated live.
- Memory extraction is launched when a session ends while the app process is alive; there is no durable pending-extraction job across process termination.
- The fallback voice transports described in the plan are intentionally not implemented until live evidence shows the first candidate fails a required criterion.

## Repository documents

- `IMPLEMENTATION_PLAN.md` — authoritative specification (do not rewrite to reduce scope).
- `IMPLEMENTATION_STATUS.md` — persistent implementation and verification checkpoint.
- `AGENTS.md` — durable repository conventions for future coding agents.
- `CONTRIBUTING.md` — contribution rules.
- `docs/architecture/` — component boundaries and decision records.
- `docs/testing/` — offline, emulator, live, and physical procedures.
- `docs/privacy/` — data handling and retention.

## License and distribution

No license is granted or assumed. This repository is not authorized for publication, distribution, or release without explicit owner decisions on licensing, distribution, and accessibility use.
