# Contributing to DroiDive

## Ground rules

- Work in English for all project-authored material. Preserve user-provided and observed third-party text verbatim.
- Use synthetic data exclusively in tests, fixtures, examples, and documentation.
- Never commit API keys, bearer tokens, real transcripts, contact names, device captures, signing material, local machine paths, build caches, or generated output.
- Do not add a license, publish, push, or create releases without explicit owner authorization.
- Keep production engine logic generic. Do not add application-specific selectors, adapters, navigation scripts, or prompts.
- Phases 5 and 6 are out of scope; do not add partial or dormant implementations for them.

## Engineering standards

- Prefer simple, explicit Kotlin with strong types and immutable state.
- Use constructor injection, structured concurrency, bounded queues, deterministic state machines, and explicit failure handling.
- Keep audio, transport, conversation, perception, execution, storage, and memory boundaries separate.
- Do not block the main thread or hold locks while awaiting network, user input, or UI transitions.
- Test doubles belong in `:core:testing` or test source sets, never in production module graphs that create network clients.
- Do not weaken authorization, sanitization, cancellation, duplicate-prevention, or verification behavior to make a test pass.
- Update every directly affected caller and existing assertion in the same change.

## Testing expectations

- Add deterministic tests for required behavior and failure paths, not wiring-only assertions.
- The default verification path must require no credential and make no OpenAI traffic.
- Provider contract tests use local in-process mock servers or fixtures only.
- Use synthetic helper applications under `testapps/`; they must not import production DroiDive code.
- Report simulated, emulator, live-provider, and physical-device evidence separately. Never present simulation as live validation.

Common commands:

```bash
./gradlew verifyOffline
./gradlew :runtime:audio:testDebugUnitTest
./gradlew :app:assembleDebug
./gradlew :app:lintDebug
./gradlew :app:verifyPublicArtifacts
```

## Code review checklist

- Does the change preserve all safety invariants in `AGENTS.md`?
- Are failures sanitized and free of credentials or observed screen content?
- Are new strings, identifiers, prompts, and docs in English?
- Are new data paths minimal, bounded, and non-persistent where required?
- Are limits and cancellation boundaries protected against races?
- Are migrations preserving existing transcripts, cost identities, incomplete sessions, and unresolved actions?
- Is every claim of verification backed by an executed check?

## Commit messages

Use English Conventional Commits with a task reference and a brief body for consequential changes:

```text
feat(execution): enforce context-bound action authorization [P3-02]

Binds single-use approval to session generation, task revision, action,
target semantics, window, screen fingerprint, and effect. Invalidates on
state change, expiry, lock, disconnect, or speech interruption.
```
