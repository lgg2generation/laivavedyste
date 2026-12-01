# Backlog — Learn to Unlock

Changes in build order. Each runs in its own fresh session: propose → spec-reviewer → auto-approve → implement → CI → reviewers → merge → archive. A change starts only when the ones it depends on are merged.

| # | Change | Builds | Depends on | Status |
|---|---|---|---|---|
| 1 | `add-learn-app-shell` | New `learnApp` KMP module, English home screen, CI job that builds its APK and reports errors as annotations | — | Done |
| 2 | `add-backend-core` | FastAPI + Postgres + Alembic in Docker; topics, lessons, cards, reviews; CRUD; bearer token; CI job | — | Done |
| 3 | `add-fsrs-scheduling` | FSRS scheduling (stdlib port + py-fsrs oracle, shared fixture) + `POST /reviews` | 2, 4 | Done |
| 3b | `add-daily-session` | `GET /session/today`: local day window, per-day review limit, new-lesson pick | 3 | Done |
| 4 | `add-seed-content` | Phase 1 lessons and cards as Markdown files + seed.json, validator, import command | 2 | Done |
| 5 | `add-app-store` | SQLDelight store, Kotlin FSRS port + shared fixture, offline queue, on-device session | 1, 3, 3b | Done |
| 5b | `add-app-sync` | Backend `max_reviews` + `GET /reviews`, Ktor client, settings + token storage, sync engine, status card | 5 | Done |
| 6 | `add-session-screen` | Session flow: Markdown lessons, recall + MCQ cards, ratings | 5b | Done |
| 7 | `add-daily-gate-blocker` | Blocker copied from Laivavedys, daily gate, top-ups, anti-gaming, emergency unlock | 6 | Done |
| 8 | `add-rich-media` | YouTube player (IFrame API in a WebView, 80 % watched), image lessons with zoom | 6 | Done |
| 8b | `add-share-intent` | Share a URL to the app → `POST /ingest` → inbox draft; offline outbox (split from 8) | 5b, 9; runs after 8 (shared files) | Done |
| 9 | `add-news-pipeline` | LLM provider interface (Claude), safe fetcher, ingest queue + `POST /ingest`, scoring and drafting, worker every 6 h, inbox API | 3 | Done |
| 9b | `add-news-sources` | `sources` file + table, feed/HN/arXiv/GitHub/YouTube polling into the queue, weekly digest of skipped items | 9 | Done |
| 9c | `add-inbox-screen` | App inbox screen on the #9 API: read a draft, approve or archive in one tap | 6, 9 | Todo |
| 10a | `add-explain-grading` | Backend: `explain_back` card type and seed cards, grader service, `POST/GET /grades`, grade token cap | 9 | Done |
| 10 | `add-explain-it-back` | App: explain card, on-device speech-to-text, grade polling and suggested rating | 8, 10a | Todo |
| — | later | Stats and streaks, iOS blocker (Screen Time API), web admin | | Parked |
| — | later | Escape bidi/format characters in lesson Markdown text (FR-18, from the add-inbox-screen review) | 9c | Parked |
| — | later | iOS player lock-down guard: forbid `platform.WebKit` / `WKWebView` in `iosMain` before the iOS player ships (FR-16) | 8 | Parked |
| — | later | Share intent: trim non-ASCII trailing punctuation (…, 。, ») from shared URLs (FR-12 spec change) | 8b | Parked |
| — | later | Pipeline: shared or polled YouTube links become `youtube` lessons (title, clip, cards) instead of failing as "too little text" | 8b, 9b | Parked |

Edgar's decisions (2026-12-01): auto-approve after spec-reviewer Ready; fresh agent per change; app + backend in this repo; Claude merges after CI and reviewers pass; Claude API now, local model later; mini PC + Tailscale; daily gate + top-ups; English UI; seed content goes straight in; admin in the app only; Android on-device speech-to-text.
