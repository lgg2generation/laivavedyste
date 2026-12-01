# Change: add-news-pipeline

## Why

The seed (#4) covers Phase 1, but AI engineering moves every week. The design doc's second pillar is "a library that stays current": new articles become a short lesson and a few cards, and they wait in an inbox until Edgar approves them, so his deck only ever holds material he chose. This needs three things the backend does not have yet: one place where every LLM call goes (NFR-01, Edgar: "Claude now, local later"), a worker that fetches untrusted web pages safely, and an inbox.

The whole pipeline does not fit one session, so it is split (see "Split" below). This change builds the processing path end to end for items sent in through `POST /ingest`; the next one, `add-news-sources` (#9b), feeds the same queue from RSS/Atom, Hacker News, arXiv, GitHub releases and YouTube.

## What changes

- **LLM gateway** `learn_backend/llm/`: one provider interface, `complete_json(system, data_blocks, schema, …) -> LlmResult`. `ClaudeProvider` calls the Anthropic Messages API over `httpx` with a forced tool call whose `input_schema` is the schema; model names come only from env (`LLM_MODEL_SCORE`, `LLM_MODEL_DRAFT`, both Haiku-class now; Sonnet for grading arrives with #10). Retries with backoff on 429/5xx/529, honouring `retry-after`. `FakeProvider` records every call for tests. Every reply is validated against the JSON schema locally before use. Every call is logged as an `llm_calls` row (purpose, model, tokens, outcome).
- **Untrusted text is data** (SEC-01): task instructions live only in the system prompt; article text, page title and the ingest note are passed as data blocks fenced by a per-call random boundary the article cannot guess; model output is a schema-checked JSON object, never executed, never fetched, never able to change a lesson's status.
- **Safe fetcher** (SEC-03, new ID): stdlib `http.client`, http(s) on ports 80/443 only, DNS resolved once and every address checked (`is_global`, not multicast — this blocks loopback, RFC 1918, link-local incl. 169.254.169.254, Tailscale's 100.64.0.0/10, ULA, IPv4-mapped forms), NAT64 `64:ff9b::/96` unwrapped too, the connection made to the checked address (no second lookup), every redirect re-checked, 5 MiB and a 20 s deadline enforced on every read including headers, HTML/plain text only. A stdlib HTML → text extractor (no new dependency).
- **Queue** (Alembic `0006`): `ingest_items` (url, canonical url (unique), title, content hash, status `new`/`scored`/`drafted`/`skipped`/`failed`, relevance 0–10, reason, topic, lesson, attempts) and `llm_calls`.
- **`POST /ingest`** (FR-14): `{url, note?}` queues an item; idempotent on the canonical URL (tracking parameters, fragment, host case, default port, trailing slash ignored). `GET /ingest/items[?status=]` and `GET /ingest/items/{id}` show where an item is. The API never fetches anything.
- **Processing** (FR-13): a run takes up to `PIPELINE_MAX_ITEMS_PER_RUN` items: skip if the canonical URL is already a lesson's `source_url`; fetch → extract → content-hash dedupe → score (0–10, reason, topic from the existing topic slugs) → keep ≥ 6 (items sent by hand through `POST /ingest` skip this threshold, orchestrator's decision; their score is still recorded) → draft a ~3-minute text lesson and 3–5 cards → check the draft with the API's rules plus the seed's quality rules (word count, `## Key points`, recall answers ≤ 60 chars, MCQ shape, https links, dated volatile facts) → one repair attempt → create the lesson (`inbox`, `source_url` = canonical URL) and its cards in one transaction. Budget caps per run (items, tokens) and a rolling 24-hour token cap summed over `llm_calls`.
- **Worker** `python -m learn_backend.worker run-once | loop`: same package and image, new compose service `worker` with no published ports; `loop` runs every `PIPELINE_INTERVAL_HOURS` (default 6) under a Postgres advisory lock. Only the worker gets `ANTHROPIC_API_KEY`; the `api` service never sees it.
- **Inbox API** (FR-11): `GET /inbox` (inbox lessons with their cards and the item's relevance and reason), `POST /inbox/{lesson_id}/approve` (→ `active`, moved to the end of its topic), `POST /inbox/{lesson_id}/archive` (→ `archived`); one request each, so the app screen (#9c) can do it in one tap. Pipeline lessons are always created as `inbox`; `POST /lessons` keeps FR-03's default.
- **Checks**: `scripts/check_llm_boundary.py` (no provider host, SDK import, key variable or hard-coded Claude model id in `backend/src` outside `learn_backend/llm/`; no import of `pipeline.fetch` from `api/` or `main.py`) in the `Backend tests` job; `check_compose_binding.py` also requires `worker` to publish nothing and `ANTHROPIC_API_KEY` to appear only in `worker`.

## Split

| # | Change | Builds | Depends on |
|---|---|---|---|
| 9 | `add-news-pipeline` (this) | LLM gateway, safe fetcher, queue, `POST /ingest`, processing, worker, inbox API | 3 (Done) |
| 9b | `add-news-sources` | `sources` table and file, feed/HN/arXiv/GitHub/YouTube pollers feeding the queue, weekly digest of skipped items | 9 |
| 9c | `add-inbox-screen` | App inbox screen (one tap approve/archive) on the #9 API | 6, 9 |

FR-13's register text loses "poll sources" (now FR-20 in #9b); the 6-hour schedule stays in FR-13 because the worker built here runs on it.

## Requirement IDs

- FR-11 Inbox: new content waits for approval; approve/archive — `specs/content/spec.md` (ADDED; the backend half — the screen is FR-22, #9c)
- FR-13 News pipeline: every 6 h, dedupe, score relevance 0–10, keep ≥ 6, write lesson + 3–5 cards — `specs/pipeline/spec.md` (ADDED; new capability `pipeline`)
- FR-14 `POST /ingest` webhook adds an item to the pipeline — `specs/pipeline/spec.md` (ADDED)
- SEC-01 Fetched content and user answers are data, never instructions to the model — `specs/pipeline/spec.md` (ADDED; fetched text, titles and notes here; #10 extends it to spoken answers)
- SEC-03 News fetcher blocks non-public addresses, re-checks redirects, caps size and time — `specs/pipeline/spec.md` (ADDED; **new ID**, added to the register as Planned)
- NFR-01 All LLM calls go through one provider interface in `backend/llm` — `specs/backend/spec.md` (ADDED)
- SEC-02 Secrets only in env — `specs/backend/spec.md` (MODIFIED: the provider key joins the secrets list and the `${…}`-only compose check)

New IDs added to the register as Planned: SEC-03 (this change), FR-20 and FR-21 (#9b), FR-22 (#9c).

## Test seams

- **Pure stdlib functions** (`tests/unit/`, local: `cd backend && python3 -m pytest tests/unit`): `pipeline.urls.canonical_url(url)`, `pipeline.netpolicy.is_blocked_address(ip)`, `pipeline.fetch.fetch(url, *, resolve, connect, policy, limits)` against fake resolvers/connect spies and a local `http.server` on 127.0.0.1 (the test passes a policy that allows exactly 127.0.0.1), `pipeline.extract.html_to_text(html)`, `llm.schema.validate(instance, schema)`, `llm.prompting.render_data_blocks(blocks, boundary)`, `llm.fake.FakeProvider` (records `system`, `data_blocks`, `schema`, rendered user text), `content_quality.draft_errors(draft, topics)`, `worker.settings.load_worker_settings(env)` / `llm.settings.load_llm_settings(env)`, `worker.run_loop(run, sleep, interval_s, iterations)`.
- **Scripts** (`scripts/tests/`, local `unittest`): `check_llm_boundary.py`, `check_compose_binding.py` (new worker/key rules), on temp trees and JSON fixtures.
- **Claude provider** (`tests/llm/`, CI — needs `httpx`): `ClaudeProvider` with an `httpx.MockTransport` and an injected `sleep` spy; observed through the recorded request (URL, headers, JSON body) and the returned `LlmResult` / raised error. No real network call anywhere in the suite.
- **Pipeline through a database session** (`tests/db/`, CI): `pipeline.process.run_once(session, *, provider, fetch, settings, now)` with `FakeProvider` and a fake `fetch`; observed through `ingest_items`, `lessons`, `cards`, `llm_calls` rows and the FakeProvider call records. `worker.acquire_run_lock(connection)` / `release_run_lock` on a second connection opened from the engine.
- **HTTP API** (`tests/api/`, CI): `POST /ingest`, `GET /ingest/items[/{id}]`, `GET /inbox`, `POST /inbox/{id}/approve|archive` through `TestClient`; inbox rows created by `run_once` with the fakes or through `POST /lessons`.
- **CI job** `Backend tests`: Alembic up/down/up, the boundary check, the compose check. Read with `scripts/ci-status.sh change/add-news-pipeline`.

## Out of scope

- Polling sources, the `sources` table, feed parsing, the weekly digest of skipped items (#9b, FR-20, FR-21).
- The app's inbox screen (#9c, FR-22) and the share sheet (#8, FR-12).
- Embedding-based dedupe with pgvector (deferred; `design.md` §5), a local Ollama provider (the interface allows it; no code), Sonnet grading (#10).
- Rich lesson types from the pipeline: every draft is a `text` lesson; YouTube/image lessons from the news come with #8/#9b.
- Forcing a skipped item through ("keep anyway"), editing a draft in the inbox (Edgar can `PATCH` lessons and cards already), sources/item deletion, re-scoring, pagination beyond a fixed limit.
- Money cost in euros/dollars: `llm_calls` records tokens per model; prices change too often to hard-code.
- Running it on the mini PC: Edgar sets `ANTHROPIC_API_KEY` and the model names in `backend/.env` and runs `docker compose up -d --build` by hand.
- Laivavedys (`composeApp/`, `iosApp/`) and `learnApp/` — untouched.

## Changes during implementation

- NFR-01 "Every call is logged": an invalid draft always gets its one repair call (FR-13), so the scenario now has three calls and three rows (score, draft, repair) instead of two. The test drives the real `ClaudeProvider` over an `httpx.MockTransport`, so the key is really sent and checked absent from rows and logs.
- Design-level only (no spec text changed):
  - `Provider` gained `model_for(role)`, so the run can log the model of a call that failed.
  - `run_once(..., lock_connection=None)` takes the run lock itself when given a connection (the "Runs do not overlap" scenario); the worker passes a dedicated AUTOCOMMIT connection. The lock helpers live in `pipeline/lock.py` and are re-exported from `worker`.
  - `content_quality.draft_errors(draft)` takes no topic list (the score schema's enum already limits topics).
  - `llm_calls.item_id` is `ON DELETE SET NULL`, so the token log outlives a deleted item.
  - The worker knows its schema head as `worker.SCHEMA_HEAD` (a unit test checks it against `alembic/versions`); CLI usage errors exit 2.
  - An invalid score or draft reply that fails its schema is logged with our validator's messages (field paths, no values) in `llm_calls.error`.
- After security and code review (2026-12-01):
  - **Blocking fixed:** a page declaring `charset=idna` (or another codec that raises) made `html_to_text` raise and wedged the queue. `_decode` now falls back to UTF-8 on `LookupError`/`UnicodeError`/`ValueError`, and `run_once` has a per-item backstop: any unexpected error rolls back, logs only the error type and counts as a transient error (`internal error: <type>`), so the item fails after 3 runs and later items keep flowing (FR-13 text extended).
  - Transactions: fetched title, text length and content hash are held in memory and written only with the item's next status; every read (including the budget check) ends with a commit, so no transaction is open during fetches or model calls (tested with a guard on every call). A budget stop or `ProviderFatal` leaves the item exactly as it was (FR-13 text extended).
  - A model call whose reply was lost (no HTTP status) records an estimated token count that counts against both budgets (NFR-01 text extended).
  - SEC-03: site-local `fec0::/10` and IPv4-translated `::ffff:0:0:0/96` are blocked (scenario gains two rows); the TLS handshake runs non-blocking under the overall deadline (SEC-03 text names it).
  - The fetcher is given the item's canonical URL (IDNA host, no tracking parameters).
  - `scripts/check_llm_boundary.py` also fails when `api/` or `main.py` imports `pipeline.process` or `worker`; an API test checks in a fresh interpreter that `create_app` loads neither them, the fetcher nor the Claude provider.
  - `llm_calls.created_at` and `processed_at` use the call time (the run's `now` plus elapsed time), not the run start.
  - A failing `release_run_lock` is logged and cannot mask the run's own error.
  - The migration adds `ix_ingest_items_lesson_id`; deleting a drafted lesson answers 409.
  - Test helpers merged into `tests/drafthelpers.py` (stdlib) and `tests/llmhelpers.py`.
- After the security re-check (2026-12-01):
  - `ProviderError`, `InvalidOutput` and `LlmResult` carry `unconfirmed_attempts` (attempts that ended in a transport error or timeout, retries included); the run records the token estimate once per such attempt, whatever the final outcome (e.g. two timeouts then a final 529 count twice the estimate against both budgets).
  - The per-item backstop drops the staged fetch data before counting the attempt; the TLS handshake waits with a `selectors` selector instead of `select.select`.
- Rebased onto the default branch after add-app-sync (#5b) landed with Alembic `0005` (on `0003`): this change's migration is renumbered `0004_news_pipeline` → `0006_news_pipeline` (`down_revision` `0005`) and `worker.SCHEMA_HEAD` is `0006`. Register conflicts resolved keeping FR-10/FR-19 from add-app-store/add-app-sync and this change's FR-11, FR-20–FR-22 rows.

**Approved:** auto (spec-reviewer Ready), 2026-12-01
