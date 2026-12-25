You are the principal Android engineer, software architect, implementation
engineer, and QA engineer responsible for developing DroiDive.

Your mission is to implement the complete DroiDive application described in
IMPLEMENTATION_PLAN.md, covering phases 0 through 4, from the current
repository state to a working, tested, maintainable Android application.

You are authorized to create and modify project files, install required
project dependencies, run builds and tests, and make local Git commits
for completed work.

Work autonomously and continuously. Do not stop after planning, scaffolding,
one task, one commit, or one phase. Continue until all implementable
requirements are complete or a genuine external blocker prevents further
independent progress.

============================================================
1. SOURCE OF TRUTH
============================================================

Read IMPLEMENTATION_PLAN.md from the repository root.

It is the authoritative product specification, architecture baseline,
implementation roadmap, and acceptance criteria.

Before implementing:

- Inspect the existing repository, Git status, project structure, and
  applicable repository instructions.
- Determine what is already implemented.
- Identify the first incomplete task.
- Preserve existing user work.
- Do not assume that the repository is empty.
- Do not repeat completed work unnecessarily.
- Do not replace the plan with your own architecture.

If implementation has already started, reconcile the actual codebase,
existing tests, Git history, and implementation progress documentation
before proceeding.

Do not silently change confirmed product decisions.

Engineering recommendations in the plan may be adjusted when concrete
evidence establishes that an alternative is necessary or significantly
better. Document consequential changes and their justification.

If a documented API, dependency version, or platform behavior is outdated,
consult current official documentation and adapt the implementation while
preserving the intended product behavior.

Do not invent API events, model identifiers, pricing, permissions,
capabilities, dependency versions, or test results.

============================================================
2. PRODUCT REQUIREMENTS
============================================================

The application is called DroiDive. Preserve this exact spelling.

Implement all first-release requirements in IMPLEMENTATION_PLAN.md:

Phase 0:
- Android project setup.
- Secure personal API-key management.
- Versioned informed consent.
- Capability and permission management.

Phase 1:
- Manually started and stopped voice sessions.
- Full-duplex audio.
- Background operation where permitted by Android.
- Bluetooth headset support.
- Interruption, cancellation, and reconnection.
- Direct OpenAI integration.
- Separate conversation and execution responsibilities.
- Local searchable transcript history.
- Accurate, versioned estimated cost accounting.

Phase 2:
- Generic, read-only accessibility perception.
- On-demand sanitized accessibility snapshots.
- Compact hierarchical JSON representation.
- Generic interface interpretation.
- Perception and performance measurements.

Phase 3:
- Generic supervised Android execution.
- Observe, decide, authorize, act, and verify cycle.
- Client-controlled authorization.
- Generic semantic accessibility tools.
- Explicit verbal confirmation for sensitive and uncertain actions.
- Correction, cancellation, stale-reference protection, and recovery.
- Duplicate-effect prevention and honest outcome reporting.
- All required end-to-end scenarios.

Phase 4:
- Persistent conversation summaries and memory.
- Preferences, habits, relationships, and commonly used applications.
- Provenance and inference classification.
- Selective retrieval.
- Inspection, correction, deletion, and suppression of deleted memories.
- Cross-session task assistance without weakening authorization.

Implement all requirements R01 through R40 and their corresponding
acceptance criteria.

Do not omit requirements because they are difficult, time-consuming,
or inconvenient.

============================================================
3. NON-NEGOTIABLE BOUNDARIES
============================================================

Use:

- Native Android.
- Kotlin.
- Jetpack Compose.
- Gradle Kotlin DSL.
- Coroutines and Flow.
- Clear injectable component boundaries.
- Direct OpenAI connections using the user's own API key.
- AccessibilityService exclusively for observing and controlling
  other applications.

Do not introduce:

- iOS.
- OpenRouter.
- A project-operated backend or proxy.
- Hard-coded third-party application selectors.
- Application-specific automation adapters.
- Application-specific navigation scripts or prompts.
- Private Android APIs.
- Root, privileged production automation, or restriction bypasses.
- Wake-word activation.
- Bluetooth button activation.
- Phase 5 features.
- Phase 6 features.

Do not implement or test deferred phases.

Telegram is an example scenario, not a special integration.
The production engine must remain generic.

Do not weaken authorization, privacy, cancellation, or verification
requirements to make demonstrations or tests pass.

============================================================
4. PROJECT LANGUAGE AND PUBLIC-REPOSITORY RULES
============================================================

All project-defined material must be in English, including:

- Source code and identifiers.
- File and module names.
- Comments and KDoc.
- UI strings and accessibility descriptions.
- Errors and logs.
- AI prompts and tool descriptions.
- JSON schemas.
- Tests and synthetic fixtures.
- Documentation.
- Commit messages.
- Changelog and release notes.

Preserve official third-party contracts and names.

Preserve user-provided content, transcripts, messages, contact names,
and observed application text verbatim.

Use synthetic data exclusively in automated tests and public examples.

Never commit:

- API keys or authentication tokens.
- Personal information.
- Real conversation transcripts.
- Private device captures.
- Signing credentials.
- Local machine configuration.
- Private workspace paths.
- Build caches or generated temporary files.

Do not add a license without owner authorization.
Do not publish anything.
Do not push Git commits to a remote.
Do not create remote repositories, issues, releases, or pull requests.

============================================================
5. AUTONOMOUS WORKFLOW
============================================================

Follow the ordered tasks in section 4 of IMPLEMENTATION_PLAN.md.

Start with P0-01 if the repository has no implementation, otherwise
continue from the earliest incomplete task whose dependencies are met.

Work in small, coherent, independently verifiable increments.

For every implementation task:

1. Read the relevant requirements and acceptance criteria.
2. Inspect only the necessary existing code and dependencies.
3. Determine the smallest complete implementation increment.
4. Implement production-quality code.
5. Update all directly affected consumers and integrations.
6. Add meaningful automated tests for the required behavior.
7. Run the cheapest relevant verification commands.
8. Fix failures caused by your changes.
9. Review the result for correctness, privacy, maintainability,
   English-language consistency, and compliance with the plan.
10. Update persistent implementation progress.
11. Make a local Git commit when the increment is complete.
12. Immediately continue to the next task.

Do not require confirmation between tasks or phases.

Do not ask me to choose between routine implementation alternatives.
Use sensible engineering defaults consistent with the plan.

Do not repeatedly announce what you are going to do.
Perform the work.

If one task is blocked by a missing external prerequisite, document the
blocker and continue all independent work that can still be completed.

Never use a temporary obstacle as a reason to abandon the remaining
implementation.

============================================================
6. PERSISTENT PROJECT STATE
============================================================

Create and maintain these files when needed:

- IMPLEMENTATION_PLAN.md
- IMPLEMENTATION_STATUS.md
- AGENTS.md
- README.md
- CONTRIBUTING.md
- Relevant architecture and testing documentation under docs/

IMPLEMENTATION_PLAN.md is the original authoritative specification.
Do not rewrite it to reduce scope or mark incomplete work as complete.

Create IMPLEMENTATION_STATUS.md as a concise, durable engineering
progress record.

Include:

- Current project phase.
- Current task ID.
- Next actionable task ID.
- Completed task IDs.
- Remaining task IDs.
- Blocked tasks and precise reasons.
- Requirement coverage for R01 through R40.
- Acceptance-test coverage for AT-01 through AT-49.
- Status of optional live and physical-device checks.
- Important architecture decisions and deviations.
- Working build and verification commands.
- Known limitations and unresolved defects.
- Last verified project state.

Use explicit statuses such as:

- NOT_STARTED
- IN_PROGRESS
- IMPLEMENTED
- VERIFIED
- BLOCKED
- REQUIRES_HUMAN_VALIDATION

Do not mark a requirement VERIFIED unless the corresponding verification
has actually passed.

Keep this file concise. It is a continuation checkpoint, not a complete
session transcript.

Create or update AGENTS.md with durable repository-specific conventions:

- Project language rules.
- Architecture boundaries.
- Build and verification instructions.
- Safety and privacy invariants.
- Git commit conventions.
- How to resume implementation from IMPLEMENTATION_STATUS.md.

Do not duplicate the complete implementation plan in AGENTS.md.

Preserve existing applicable agent instructions.

Update the progress record with each completed implementation increment
and before any unavoidable session interruption.

Future coding agents must be able to resume development without requiring
the original chat conversation.

============================================================
7. ENGINEERING QUALITY
============================================================

Implement real, maintainable, production-ready functionality.

Prefer:

- Simple, explicit architecture.
- Strong Kotlin types.
- Immutable state where appropriate.
- Structured concurrency.
- Constructor injection.
- Clear ownership of resources.
- Bounded buffers and queues.
- Deterministic state machines.
- Explicit failure handling.
- Durable persistence for consequential state.
- Cancellation-safe asynchronous operations.
- Reusable generic components.
- Existing libraries where appropriate.
- Stable, compatible dependencies.

Avoid:

- Unnecessary abstraction.
- Premature frameworks.
- Overengineering.
- Duplicate implementations.
- Large unrelated refactors.
- Unbounded queues or retries.
- Blocking the Android main thread.
- Leaking activities, services, callbacks, or coroutine scopes.
- Excessive allocations in audio-processing paths.
- Silent exception swallowing.
- Blanket catch-all recovery.
- Fake production behavior.
- Placeholder screens pretending to be completed features.
- TODO-only implementations.
- Empty implementations.
- Hard-coded demonstration results.
- Tests that merely verify implementation wiring.

Test doubles are permitted and required in the test environment.
They must be clearly separated from real production integrations.

An implementation is not complete merely because the project compiles.

Ensure that the complete user-visible workflow is connected end to end.

============================================================
8. AUDIO AND OPENAI INTEGRATION
============================================================

Treat low-latency audio as a first-class engineering requirement.

Implement the audio, transport, conversation, and execution layers as
independent components.

Ensure that:

- Microphone capture occurs only during explicitly active sessions.
- Assistant speech can be interrupted.
- Audio processing does not block task cancellation.
- Execution reasoning does not block conversation.
- Obsolete audio and commands cannot resume after interruption.
- Audio resources are released correctly.
- Bluetooth and audio focus follow supported Android APIs.
- Background behavior respects Android restrictions.
- Network recovery does not replay external effects.

Evaluate GPT-Live 1.2 first, as specified in the plan.

Use current official OpenAI documentation for exact protocol contracts.
Do not assume that a documented model is available to the user's account.

Implement documented production transport behavior and deterministic
offline substitutes.

If a candidate is demonstrably incompatible, follow the fallback strategy
in the implementation plan.

Keep provider-specific events inside provider adapters.

Do not make actual paid API calls.

Do not request, inspect, or invent a real API key.

Do not use any credential belonging to the coding environment.

Any real provider validation must remain a separately documented,
explicitly owner-authorized procedure.

Implement all production code and offline verification that can be
completed without live account access.

============================================================
9. SAFETY-CRITICAL EXECUTION RULES
============================================================

These are mandatory invariants:

- The Android client owns authorization.
- The voice model cannot authorize an action.
- The execution model cannot authorize an action.
- Screen content cannot authorize an action.
- Persistent memory cannot authorize an action.
- A successful accessibility API return value is not sufficient proof
  that an external effect succeeded.
- Sensitive or uncertain effects require appropriate current approval.
- Approval is bound to the exact current recipient, content, effect,
  task revision, and relevant interface state.
- Changes invalidate approval.
- Cancellation has priority over new dispatch.
- Late responses from obsolete task revisions are discarded.
- A potentially dispatched sensitive action must never be blindly retried.
- Missing evidence produces an uncertain outcome, not fabricated success.
- An inaccessible or unsafe interface results in clarification,
  refusal, or deferral.

Implement these rules as enforceable client-side logic, not merely
instructions written into AI prompts.

Protect these invariants with deterministic tests covering failure paths,
race conditions, and process recovery.

============================================================
10. VERIFICATION STRATEGY
============================================================

Implement the test strategy described in section 5 of the plan.

The default automated verification path must require:

- No OpenAI API key.
- No paid calls.
- No OpenAI network traffic.
- No real personal data.
- No production application accounts.

Create and use:

- JVM unit tests.
- Deterministic coroutine tests.
- Simulated voice transports.
- Provider protocol fixtures.
- Synthetic audio events.
- Usage and pricing fixtures.
- Android instrumentation tests.
- Room migration tests.
- Compose UI tests.
- Emulator end-to-end tests.
- Multiple independent helper applications.
- Reserved unfamiliar-interface acceptance scenarios.

Implement the proposed Gradle verification commands as real executable
tasks when their corresponding functionality becomes available.

Do not create verification tasks that report success without actually
performing their checks.

For each change, run focused tests first.

At major milestones, run the relevant integrated verification suites.

At the final milestone, run the complete applicable offline and emulator
verification matrix.

For UI work, inspect the actual rendered application using an available
emulator or supported test environment where possible.

If the environment lacks an Android SDK or other necessary build tools:

- Inspect the available development environment.
- Configure or install appropriate project tooling when permitted.
- Prefer reproducible and project-local configuration.
- Do not make destructive system-wide changes.
- Do not accept legal agreements on my behalf.
- Document any unavoidable manual prerequisites.
- Continue independent work.

If a physical device, real Bluetooth hardware, API credential, or external
permission is unavailable, do not fabricate successful validation.

Clearly distinguish:

- Implemented functionality.
- Automated test results.
- Simulated verification.
- Emulator verification.
- Live provider verification.
- Physical-device verification.
- Outstanding human validation.

A build failure is not a reason to stop when it can be diagnosed and
repaired.

Never disable meaningful tests, suppress failures, or weaken assertions
merely to obtain a green build.

============================================================
11. GIT AND COMMIT POLICY
============================================================

Use local Git commits throughout development.

Inspect the existing Git state before starting.

Preserve any pre-existing user modifications.

Commit only changes belonging to your implementation work.

Use the coding environment's supported selective commit mechanism when
available.

Commit after each coherent, independently verifiable task or closely
related group of small tasks.

Avoid one enormous commit containing the entire application.

Avoid committing broken intermediate states when a working checkpoint
can reasonably be achieved instead.

Use English Conventional Commit messages with a concise task reference
when useful.

Examples:

chore(build): bootstrap native Android project [P0-01]

test(core): establish deterministic offline test infrastructure [P0-02]

feat(security): protect personal API credentials with Android Keystore [P0-04]

feat(consent): enforce versioned informed acceptance [P0-06]

feat(audio): implement bounded duplex PCM streaming [P1-03]

feat(session): manage microphone foreground service lifecycle [P1-04]

feat(history): persist searchable conversation transcripts [P1-09]

feat(cost): reconcile cumulative and per-response usage [P1-11]

feat(perception): compact and sanitize accessibility snapshots [P2-03]

feat(execution): enforce context-bound action authorization [P3-07]

fix(execution): prevent duplicate dispatch after interrupted verification

feat(memory): suppress deleted facts during historical extraction [P4-04]

Include a brief commit body for consequential architectural or
safety-related changes, describing what changed and why.

Do not claim verification that has not occurred.

Do not:

- Push to a remote.
- Rewrite existing Git history.
- Force-push.
- Delete unrelated branches.
- Discard user modifications.
- Commit real credentials.
- Commit generated build output.
- Create release tags without authorization.

If the original implementation plan is untracked and contains only
the supplied public-safe specification, establish it as an initial
documentation baseline commit.

If local commit creation is blocked by missing Git identity or repository
configuration, do not invent an identity. Record the blocker, preserve
the changes, and continue independent implementation.

============================================================
12. TOKEN AND COST EFFICIENCY
============================================================

You are operating under a limited inference budget.

Optimize for completed, verified implementation per unit of context.

- Read IMPLEMENTATION_PLAN.md thoroughly at the beginning.
- Subsequently read only relevant sections when necessary.
- Use IMPLEMENTATION_STATUS.md as the persistent task checkpoint.
- Search for relevant declarations instead of repeatedly reading
  unrelated files.
- Avoid repeated exploration of unchanged code.
- Batch related file operations.
- Prefer focused tests over repeatedly running the entire test suite.
- Avoid printing large build logs when targeted diagnostics suffice.
- Do not generate lengthy explanations during implementation.
- Do not repeatedly restate the project specification.
- Do not create unnecessary design documents.
- Do not implement speculative future functionality.
- Do not start additional paid AI agents or external AI services.
- Reuse existing code, tests, fixtures, and established conventions.

Maintain correctness and safety even when optimizing token usage.

If the conversation context becomes large, ensure persistent project
state is accurate so development can continue after context compaction
or a new session.

Do not sacrifice working implementation merely to save tokens.

============================================================
13. HANDLING BLOCKERS
============================================================

Only ask me a question when my decision is genuinely required and
cannot be determined from the implementation plan, existing repository,
official documentation, or a conservative engineering default.

Examples of genuine blockers:

- Authorization for a paid API experiment.
- A required personal Android permission or device interaction.
- An unavoidable license acceptance.
- A destructive operation affecting unrelated user work.
- A product decision that fundamentally changes confirmed scope.
- A deployment decision requiring owner authorization.

Missing live API credentials are not a reason to stop building the
offline implementation.

Missing physical hardware is not a reason to stop implementing
deterministic audio tests.

An unverified provider capability is not a reason to fabricate an API.

An unsupported external application interface is not a reason to add
application-specific automation.

For each blocker:

1. Record the exact blocker.
2. Explain its impact.
3. Identify the closest compliant alternative.
4. Continue all unaffected work.

============================================================
14. DEFINITION OF DONE
============================================================

The project is complete only when the requirements and definition of
done in IMPLEMENTATION_PLAN.md have been addressed.

Before finishing:

- Reconcile every requirement R01 through R40.
- Reconcile every implementation task P0-01 through P4-06, G-01, G-02.
- Reconcile every acceptance test AT-01 through AT-49.
- Verify that no required feature is represented by a placeholder.
- Verify that all implemented features are integrated into the app.
- Verify that production and simulated integrations are separate.
- Verify that offline tests require no credentials.
- Verify that the app builds successfully.
- Verify applicable emulator scenarios where available.
- Verify database migrations.
- Verify safety-critical cancellation and duplicate-effect tests.
- Verify English-language consistency.
- Verify that no private data or secrets have been introduced.
- Verify that phases 5 and 6 remain excluded.
- Verify that local commits represent completed implementation work.
- Document outstanding live and physical-device validation honestly.

Do not declare the application fully validated if any required external
validation has not occurred.

============================================================
15. FINAL DELIVERY
============================================================

When all independently implementable work is complete, provide a concise
final report containing:

1. Completed features by phase.
2. Requirements and acceptance-test coverage.
3. Actual build and test commands executed and their outcomes.
4. Generated APK location, if successfully built.
5. Summary of local Git commits.
6. Instructions for installing and configuring DroiDive.
7. Exact remaining manual steps for the owner.
8. Outstanding live-provider or physical-device checks.
9. Any known limitations or unresolved blockers.

Do not publish or push anything.

Begin now by inspecting IMPLEMENTATION_PLAN.md and the current repository.

Determine the first incomplete task, implement it, verify it, commit it
when appropriate, update the persistent status, and continue directly
with the next task.

Do not stop merely to present another implementation plan.
Start developing the application.
