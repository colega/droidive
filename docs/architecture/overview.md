# Architecture overview

## Layering

```text
UI (Compose feature modules + MainActivity + DroidiveViewModel)
        |
Application composition root and foreground service (app)
        |
Session runtime (runtime:session + app SessionManager)
   |            |               |
Audio       Voice transport    Task coordinator
(runtime:audio) (runtime:openai) (runtime:execution)
   |            |               |          |
Android audio  GPT-Live wire   Policy    Accessibility (runtime:perception)
               codec           Journal   Snapshot sanitizer (core:protocol)
                               Memory (runtime:memory)
        |
Persistence and security (core:storage Room/DataStore, core:security Keystore)
        |
Domain ports/models/reducers/pricing (core:domain)
```

## Trust boundaries

| Input | Trust | Permitted use |
|---|---|---|
| Explicit current user speech | Intent-bearing, fallible | Establish or revise task intent after transcript finalization and ambiguity checks. |
| Finalized approval utterance | Conditional | Authorize one matching pending action after exact prompt presentation and fresh preflight. |
| Voice model output | Untrusted | Conversation, context updates, delegation request. Cannot authorize. |
| Execution model output | Untrusted | One structured proposal per step. Unknown fields and unsupported tools are rejected. |
| Accessibility text | Untrusted external content | Evidence only. Never concatenated into developer instructions and never authority. |
| Retrieved memory | Advisory | Suggest defaults and relationships. Never authorizes an action. |
| Android permission state | Authoritative for availability | Gates capability use. |
| Local policy and action journal | Authoritative | Authorize, reject, deduplicate, recover. |

## Ownership and concurrency

- The application container owns storage, credential vault, audio engine, and the session manager.
- `VoiceSessionService` owns the foreground microphone lifecycle and notification.
- `SessionManager` owns session generation, transport connection identity, transcript ordering, audio collection jobs, task guard, approval manager, and reconnect lifecycle.
- `TaskCoordinator` owns one active mutation-capable task loop, bounded planning, preflight, dispatch, verification, and cancellation boundaries.
- Audio capture and playback run on dedicated worker threads; control paths never block on audio queues.
- A task is guarded by a thread-safe revision/cancellation guard checked before journaling, after journaling, and immediately before dispatch.
- Late results carry session generation, connection identity, delegation identity, and task revision; obsolete results are discarded while billable usage is still recorded.

## Session and task states

The session reducer in `core:domain/SessionReducer.kt` defines explicit states (`IDLE`, `CHECKING`, `BLOCKED`, `CONNECTING`, `ACTIVE`, `RECONNECTING`, `SUSPENDED`, `STOPPING`) and voice phases (`SILENT`, `LISTENING`, `SPEAKING`, `INTERRUPTING`). Capture is permitted only while `ACTIVE` with a non-silent voice phase. Cancellation has priority over every non-idle state.

The task coordinator follows observe → decide → authorize → preflight → journal → dispatch → verify. It enforces one action per reasoning step, bounded proposals, stale-reference replans, no automatic retry of sensitive effects, and conservative uncertainty reporting.

## Persistence

Room schema version 4:

1. v1: sessions, connections, transcript turns, FTS4 search index.
2. v2: usage observations, cost entries.
3. v3: tasks, action journal.
4. v4: conversation summaries, memory facts, evidence, suppressions, memory metadata.

Migrations `1→2`, `2→3`, and `3→4` are explicit, non-destructive, and preserve transcripts, cost identities, incomplete sessions, and unresolved journal records. Schemas are exported to `core/storage/schemas/`.

DataStore holds notice acceptance and the memory-enabled setting. Credential ciphertext lives in `noBackupFilesDir`.
