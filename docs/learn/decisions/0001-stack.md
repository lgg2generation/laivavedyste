# ADR-0001: Learn to Unlock stack

- **Status:** Accepted
- **Date:** 2026-12-01

## Decision

| Area | Choice | Why |
|---|---|---|
| App | Kotlin Multiplatform + Compose Multiplatform, new Gradle module `learnApp` beside Laivavedys's `composeApp` | Same stack as Laivavedys, so iOS later reuses the shared UI. Edgar asked for the same repo for now |
| Blocker | Copy Laivavedys's `BlockerService` / `BlockActivity` / `FocusGate` into `learnApp` (not a shared module) | The learn app moves to its own repo later; a copy moves with it |
| Local store | SQLDelight | KMP-native SQL with Android and iOS drivers |
| HTTP | Ktor client + kotlinx.serialization | KMP-native |
| Scheduling | FSRS: `py-fsrs` on the backend, a small Kotlin port in the app for offline reviews, both checked against one shared fixture | Best open benchmark results; offline needs it on the device |
| Backend | FastAPI, SQLAlchemy 2, Alembic, Postgres 16 (+ pgvector later for dedupe), `uv` | Edgar's stack (Gidas, SustainAI) |
| Worker | Same Python package, separate process on a 6-hour schedule | One codebase, one image |
| LLM | `backend/llm` provider interface; Claude API first (Haiku for drafting cards, Sonnet for grading), local Ollama later | Edgar: "Claude now, local later" |
| Hosting | Docker Compose on the Dell mini PC, bound to the Tailscale interface; bearer token per device | Private, free, reachable from anywhere |
| YouTube | IFrame Player API in a WebView with the app ID as Referer | The native Android player API is gone since 2023 |
| Speech-to-text | Android `SpeechRecognizer`, on-device only; typing otherwise | Free; Edgar's choice |
| Build check | GitHub Actions; errors surfaced as `::error::` annotations | The agent sandbox has no Android SDK or package downloads |

## Amended 2026-12-01: FSRS runtime

Runtime uses a stdlib port of py-fsrs 6.3.4, checked against py-fsrs in CI on every push, because the agent sandbox can't install packages and the Kotlin port needs the shared fixture anyway. The py-fsrs choice in the Scheduling row above was the orchestrator's, not Edgar's; this amendment is the orchestrator's too (change `add-fsrs-scheduling`). Edgar may revert.

## Amended 2026-12-01: app transport over the tailnet (Hosting)

The app talks plain HTTP to the backend over the tailnet, and only to `*.ts.net` (Tailscale MagicDNS) names; WireGuard encrypts the transport. The Android network security config permits cleartext for `ts.net` subdomains only, checked in CI. Risk: if a `*.ts.net` name resolves outside the tailnet (MagicDNS off, a public DNS answer), the bearer token is sent in clear. Alternative: `tailscale serve` HTTPS with a `ts.net` certificate (would need an NFR-03 change). This amendment is the orchestrator's (change `add-app-sync`); Edgar may switch.

## Amended 2026-12-01: grading process

Explain-it-back grading (FR-24) runs in a separate `grader` compose service (same image, no port) that holds the provider key, not in the API: the API stays key-free, the phone polls `GET /grades/{id}`. The orchestrator's choice (change `add-explain-grading`); Edgar may switch to synchronous grading in the API.

## Amended 2026-12-01: speech-to-text

The row's "on-device where available" means: on-device recognition only (`SpeechRecognizer.createOnDeviceSpeechRecognizer`); where the phone has none, the explain card offers typing only, and no audio leaves the device (Edgar's answer: "Android on-device speech-to-text"; change `add-explain-it-back`).

## Consequences

- Kotlin and backend code are verified in CI, not locally. Keep commits small so a red build points at one task.
- iOS needs the Screen Time API, a Mac and Apple's FamilyControls entitlement; parked until Android works.
