# Requirements register — Learn to Unlock

Index of requirement IDs. A requirement's text lives in `openspec/specs/<capability>/spec.md` once its change is archived; until then, in the change's spec deltas. Status: **Planned** (here only) · **Proposed** (in an open change) · **Spec** (archived).

| ID | Requirement | Capability | Change | Status |
|---|---|---|---|---|
| FR-01 | Build today's session: due reviews (max 20, configurable), then 1 new lesson and its cards | sessions | add-daily-session, add-app-store, add-explain-grading | Proposed |
| FR-02 | Schedule cards with FSRS (Again/Hard/Good/Easy) | scheduling | add-fsrs-scheduling | Spec |
| FR-03 | Lessons (text/image/YouTube clip/link) grouped by topic; topic + lesson CRUD | content | add-backend-core | Spec |
| FR-04 | Cards (recall, MCQ, explain-back; schema ready for later types) with read-only FSRS state; reviews table | content | add-backend-core, add-explain-grading | Proposed |
| FR-05 | Daily gate: blocked apps stay locked until today's session is complete | blocker | add-daily-gate-blocker | Spec |
| FR-06 | Top-ups: after the gate, 5 counted cards = 20 minutes | blocker | add-daily-gate-blocker | Spec |
| FR-07 | Anti-gaming: answers under 3 s or blank recall don't count toward the gate or top-ups; multiple choice counts half toward top-ups | blocker | add-daily-gate-blocker | Spec |
| FR-08 | Emergency unlock: 5 minutes, 3 per week, logged | blocker | add-daily-gate-blocker | Spec |
| FR-09 | Blocked: Instagram, Facebook, LinkedIn, YouTube, TikTok, X, Reddit (+ their sites in Chrome/Samsung Internet); never phone, SMS, messaging, maps, banking | blocker | add-daily-gate-blocker | Spec |
| FR-10 | Reviews work offline: local store, on-device FSRS, queued reviews | sync | add-app-store | Spec |
| FR-11 | Inbox: new content waits for approval; approve/archive in one tap | content | add-news-pipeline | Spec |
| FR-12 | Share a URL to the app → draft lesson in the inbox | content | add-share-intent | Proposed |
| FR-13 | News pipeline: every 6 h, dedupe, score relevance 0–10, keep ≥ 6, write lesson + 3–5 cards | pipeline | add-news-pipeline | Spec |
| FR-14 | `POST /ingest` webhook adds an item to the pipeline | pipeline | add-news-pipeline | Spec |
| FR-15 | Explain-it-back cards: on-device speech-to-text, LLM grades against the lesson | app | add-explain-it-back | Proposed |
| FR-16 | YouTube lessons play in the app (IFrame API in a WebView); done at 80 % watched | content | add-rich-media | Spec |
| FR-17 | Seed content: Phase 1 of the AI Engineer Learning Plan, active without review | content | add-seed-content, add-explain-grading | Proposed |
| FR-18 | Session screen: lessons render, cards are answered and rated, progress is shown | app | add-session-screen, add-explain-it-back | Proposed |
| FR-19 | Sync with the backend when reachable: send queued reviews, pull content, settings, sync status | sync | add-app-sync | Spec |
| FR-20 | News sources: poll RSS/Atom feeds, Hacker News, arXiv, GitHub releases and YouTube channels and queue new items | pipeline | add-news-sources | Spec |
| FR-21 | Weekly digest of skipped items in the inbox | pipeline | add-news-sources | Spec |
| FR-22 | Inbox screen in the app: review a draft, approve or archive in one tap | app | add-inbox-screen | Planned |
| FR-23 | Image lessons show their image in the app, with zoom | content | add-rich-media | Spec |
| FR-24 | Grade an explanation against its lesson: `POST /grades`, grader process, late grading | content | add-explain-grading | Proposed |
| NFR-01 | All LLM calls go through one provider interface in `backend/llm` (Claude now, local later) | backend | add-news-pipeline, add-explain-grading | Proposed |
| NFR-02 | No provider keys or provider calls in the app | backend | add-backend-core | Spec |
| NFR-03 | Backend listens only on the Tailscale interface; every request carries a bearer token | backend | add-backend-core | Spec |
| NFR-04 | App UI in English | app | add-learn-app-shell, add-daily-gate-blocker | Spec |
| NFR-05 | CI reports Kotlin compile errors, failing tests and Gradle failures as `::error` annotations with workspace-relative paths | app | add-learn-app-shell | Spec |
| SEC-01 | Fetched content and user answers are data, never instructions to the model | pipeline | add-news-pipeline, add-explain-grading | Proposed |
| SEC-02 | Secrets only in env; `.env` never committed | backend | add-backend-core | Spec |
| SEC-03 | News fetcher blocks non-public addresses (incl. Tailscale 100.64.0.0/10), re-checks redirects, caps size and time | pipeline | add-news-pipeline | Spec |
