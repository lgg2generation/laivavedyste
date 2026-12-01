# Change: add-news-sources

## Why

`add-news-pipeline` (#9) turns a queued URL into an inbox lesson, but only `POST /ingest` fills the queue. The design doc's library "stays current" because the worker watches sources on its own: RSS from Anthropic, OpenAI, Hugging Face, Google DeepMind and Simon Willison, the Hacker News front page filtered by keywords, arXiv cs.CL/cs.AI, GitHub releases of tools Edgar uses, and YouTube channel feeds. And because most items are skipped, a weekly digest lists what was dropped "so nothing big gets missed".

Split from #9 because the whole pipeline did not fit one session (see #9's proposal, "Split").

## What changes

- **`sources` table** (Alembic `0007`, on #9's `0006`) and `backend/sources.json`, the list of sources in the repo; the worker syncs the file into the table at the start of each run (create/update by `slug`, disable rows no longer in the file — never delete, items keep their `source_id`). `ingest_items` gains `source_id` (nullable FK) and `feed_summary`.
- **Pollers** (stdlib): RSS 2.0 and Atom parsing with `xml.etree.ElementTree` after an expat pre-pass that refuses any doctype or entity declaration in any encoding; the HN front page from the Algolia search API (JSON) filtered by keywords; arXiv's Atom API for cs.CL/cs.AI filtered by keywords; GitHub `releases.atom`; YouTube `feeds/videos.xml?channel_id=`. All fetched through #9's safe fetcher in a new feed mode (SEC-03 MODIFIED: feed content types; item mode unchanged).
- **Queueing**: each worker run, before processing, polls every enabled source whose `poll_interval_hours` has passed; new entries become `ingest_items` with origin `source`, canonical-URL dedupe as in #9, at most 10 per source per poll, and only entries from the last 7 days on a source's first poll. Poll errors are stored on the source (`last_error`, `consecutive_failures`) and never stop the run.
- **Feed text fallback**: when the article page yields too little text (YouTube pages, JS-only sites), the entry's feed summary is used as the article text (still a data block, SEC-01).
- **Weekly digest** (FR-21): on the first run of each ISO week, an `inbox` text lesson in topic `news` titled `Skipped in <ISO week>` lists the previous week's skipped items (title, link, score, reason; Markdown escaped, link URLs percent-encoded). No model call, no cards; Edgar archives it after reading. A nullable unique `lessons.digest_week` column keeps it to one per week.

## Requirement IDs

- FR-20 News sources: poll RSS/Atom feeds, Hacker News, arXiv, GitHub releases and YouTube channels and queue new items — `specs/pipeline/spec.md` (ADDED; new ID, Planned)
- FR-13 News pipeline — `specs/pipeline/spec.md` (MODIFIED: short pages fall back to the feed summary)
- SEC-03 News fetcher — `specs/pipeline/spec.md` (MODIFIED: feed mode accepts RSS/Atom/XML/JSON; item mode unchanged)
- FR-21 Weekly digest of skipped items in the inbox — `specs/pipeline/spec.md` (ADDED; new ID, Planned)

## Dependencies

Backlog #9 `add-news-pipeline` (queue, safe fetcher, worker, `news` topic, inbox). Must be merged first; this folder may need small edits after #9 lands (`Changes during implementation`).

## Test seams

- **Pure stdlib functions** (`tests/unit/`, local): `pipeline.feeds.parse_feed(body, content_type) -> list[FeedEntry]` (RSS/Atom/HN JSON fixtures under `tests/unit/fixtures/feeds/`), `pipeline.feeds.keyword_match(entry, keywords)`, `pipeline.sources_file.load_sources(path) -> (list[SourceSpec], errors)`, `pipeline.digest.digest_markdown(items, week)`.
- **Through a database session** (`tests/db/`, CI): `pipeline.sources.sync_sources(session, specs)`, `pipeline.sources.poll_due_sources(session, fetch, now)` with a fake `fetch` returning fixture feeds, `pipeline.digest.maybe_write_digest(session, now)`; observed through `sources`, `ingest_items` and `lessons` rows.
- **HTTP**: `GET /inbox` shows the digest lesson (CI, `tests/api/`).

## Out of scope

- A sources API or screen (the file in the repo is the admin; a web admin is parked).
- Embedding dedupe (#9 `design.md` §5), YouTube lessons of type `youtube` (#8), transcripts.
- "Keep anyway" for a skipped item listed in the digest (Edgar can `POST /ingest` a URL; it will be deduped — an open decision for later).
- Per-source relevance tuning; conditional GET (`ETag`/`If-Modified-Since`) beyond storing the headers.
- Laivavedys and `learnApp/` — untouched.

## Changes during implementation

- Rebased on #9 as merged (2026-12-01): the copied FR-13 and SEC-03 MODIFIED blocks were regenerated from `openspec/specs/pipeline/spec.md` (FR-13 now fetches the canonical URL, counts a failed lesson write and unexpected errors as transient, writes staged fetch data only with the next status; SEC-03 blocks site-local and IPv4-translated forms and puts the TLS handshake under the deadline, its address scenario has seventeen blocked rows). Only this change's additions were re-applied: the feed-summary fallback clause and scenario (FR-13; the clause also names the feed title as page-title fallback, as `design.md` §4 already said) and feed mode with its scenario (SEC-03).
- The migration is `0007_news_sources` (`down_revision` `0006`, #9's renumbered revision) instead of `0005`, and `worker.SCHEMA_HEAD` becomes `0007`.
- #9's fallback, staging and transaction rules apply to the fallback text: the summary-based text, title and content hash are staged like fetched ones and written only with the item's next status.
- `sources.json` (task 2): the sandbox's proxy refuses every feed host, so no URL could be checked live on 2026-12-01. The file lists the design's sources whose feeds were known to exist (OpenAI, Hugging Face, Google DeepMind, Simon Willison, HN Algolia, arXiv, GitHub releases of the MCP spec, LangGraph and py-fsrs); Anthropic's `news/rss.xml` is left out because Anthropic publishes no official feed there. A dead URL or a feed served with a non-feed content type shows up as `sources.last_error` after the first run; Edgar removes or fixes it in the file. No YouTube channel is listed (Edgar adds them).
- The CI image step also checks that `load_sources()` with its default path finds a valid file inside the image.
- Schema (task 3): `ingest_items` also gets an index on `source_id`; `sources` gets range checks (slug format, URL length, interval 1–168, `last_error` ≤ 500) and `lessons.digest_week` a `YYYY-Www` format check. Because origin `source` now requires `source_id`, #9's tests that insert origin-`source` items get a `test-feed` source from `pipelinehelpers.add_item` (new helper `add_source`).
- Sync and poll (task 5): `run_once` gains `feed_fetch` and `sources_path`; with them it syncs the file and polls due sources under the run lock before the item loop (a failure in either step is logged and the run goes on). The worker passes the real fetcher and `/app/sources.json`. `poll_due_sources` calls `fetch(url, mode="feed")`. On a first poll, entries without a publication date are left out (they cannot be shown to be from the last 7 days); undated entries on later polls come after dated ones. An unexpected error while polling one source is recorded as `internal error: <type>` on that source. `topic_hint` is stored but not yet passed to the scorer (no task or scenario covers it; left for a later change).
- Digest (task 7): `maybe_write_digest` runs at the start of every `run_once` (after the source steps, under the lock; a failure is logged). "Duplicates and already a lesson" are recognised as skipped items without a relevance (both are skipped before scoring). Escaping also covers `\`, `!`, `#` and `|`, and whitespace in titles and reasons is collapsed so an entry stays on one line; link URLs also get `<`, `>` and `\` percent-encoded; an item without a title shows its URL as link text. The `news` topic lookup moved to `pipeline/topics.py` (`news_topic`), shared by the drafter and the digest. `digest_week` is not exposed by the API.
- CI fix: an ORM-enabled `INSERT … ON CONFLICT DO NOTHING` reports `rowcount` -1, so the poller counts queued entries with `RETURNING id`.
- After code and security review (2026-12-01, no Blocking), Should-fix items done:
  - Later polls queue no dated entry published more than one day before the previous poll (`LATER_POLL_GRACE`), so a feed's back catalogue never trickles in 10 at a time; undated entries are still capped at 10 (FR-20 text and new scenario "Second poll queues no entry older than the first poll's window"). The first-poll scenario uses its 12:00Z clock and gains a 4 recent / 26 old / 1 undated case.
  - The digest intro no longer suggests re-sending an item to `POST /ingest` (it would be deduped). Bare URLs in digest titles and reasons are broken (`\://`, `www\.`) so GFM cannot autolink them, and `~` is escaped (FR-21 text and scenario).
  - Nits: a page without a title keeps the feed title on the item; a source whose URL or kind changes in the file is reset (`last_polled_at`, `last_error`, `consecutive_failures`, `etag`, `last_modified`), so it is polled as new; `_queue` takes a `uuid.UUID`; `_prepare` logs the poll counts (`PollReport.slugs` dropped); the URL limit is `content_rules.MAX_URL_LENGTH` and the whitespace regex `extract.WHITESPACE_RE` everywhere; the worker docstring names the digest; sync errors are logged with the real file path; `design.md` §1/§2 record the `topic_hint` and `anthropic-news` deviations.

**Approved:** auto (spec-reviewer Ready), 2026-12-01
