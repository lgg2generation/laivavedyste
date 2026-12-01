# Design: add-news-sources

Builds on `add-news-pipeline` (#9): its fetcher, queue, worker and inbox are assumed merged.

## 1. `sources` table (Alembic `0005_news_sources`)

Enum `source_kind`: `feed` (RSS 2.0 or Atom; also GitHub `releases.atom` and YouTube channel feeds), `hn` (Algolia front-page JSON), `arxiv` (arXiv Atom API).

| Column | Type | Notes |
|---|---|---|
| `id` | uuid PK | |
| `slug` | text not null unique | slug format, from the file |
| `kind` | source_kind not null | |
| `url` | text not null | http(s), ≤ 2048 |
| `enabled` | bool not null default true | false when removed from the file |
| `keywords` | jsonb not null default `[]` | case-insensitive; empty = take every entry; required non-empty for `hn` and `arxiv` |
| `topic_hint` | text null | topic slug passed to the scorer as data |
| `poll_interval_hours` | int not null default 6 | 1–168 |
| `last_polled_at` | timestamptz null | |
| `last_error` | text null | ≤ 500 |
| `consecutive_failures` | int not null default 0 | |
| `etag`, `last_modified` | text null | stored; conditional GET later |
| `created_at`, `updated_at` | timestamptz | |

`ingest_items` gains `source_id` uuid null FK sources `ON DELETE RESTRICT` and `feed_summary` text null (≤ 5 000, the entry's summary/description with tags stripped). Check: `origin = 'source'` ⇔ `source_id IS NOT NULL`.

## 2. `backend/sources.json`

```json
{"sources": [
  {"slug": "anthropic-news", "kind": "feed", "url": "https://www.anthropic.com/news/rss.xml"},
  {"slug": "simon-willison", "kind": "feed", "url": "https://simonwillison.net/atom/everything/"},
  {"slug": "hn-front", "kind": "hn", "url": "https://hn.algolia.com/api/v1/search?tags=front_page&hitsPerPage=50",
   "keywords": ["llm", "claude", "anthropic", "openai", "gpt", "mcp", "rag", "agent", "embedding", "fine-tun", "inference"]},
  {"slug": "arxiv-cl-ai", "kind": "arxiv", "url": "https://export.arxiv.org/api/query?search_query=cat:cs.CL+OR+cat:cs.AI&sortBy=submittedDate&sortOrder=descending&max_results=100",
   "keywords": ["agent", "retrieval", "tool use", "evaluation", "prompt", "reasoning"], "poll_interval_hours": 24},
  {"slug": "mcp-spec-releases", "kind": "feed", "url": "https://github.com/modelcontextprotocol/modelcontextprotocol/releases.atom"},
  {"slug": "youtube-<channel>", "kind": "feed", "url": "https://www.youtube.com/feeds/videos.xml?channel_id=<id>"}
]}
```

The implementer checks each feed URL exists as of the implementation date (OpenAI, Hugging Face, Google DeepMind, LangGraph and py-fsrs releases too) and lists only working ones; Edgar adds YouTube channels by editing the file. The file is validated by `load_sources` (stdlib; slug format and uniqueness, kind, https URL, keywords rule, interval range); errors stop the sync with `path: message` and the run continues with the table as it was. It ships in the image (`COPY sources.json ./`).

## 3. Polling

At the start of each worker run (before `run_once`'s item loop, under the same lock): `sync_sources`, then `poll_due_sources(session, fetch, now)` for enabled sources with `last_polled_at` null or older than `poll_interval_hours`. Per source:

- Fetch with #9's fetcher; `accept` widened for feeds to `application/rss+xml`, `application/atom+xml`, `application/xml`, `text/xml`, `application/json`. Same SSRF policy, 5 MiB, 20 s.
- Parse: XML bodies containing `<!DOCTYPE` or `<!ENTITY` are rejected (`feed rejected: doctype`) before `ElementTree` sees them, which rules out entity-expansion bombs and external entities. RSS `item` → link, title, `pubDate`, description; Atom `entry` → `link[rel=alternate]` (or first `link`), title, `published`/`updated`, `summary`/`content`/`media:group/media:description`; HN JSON `hits[]` → `url` (or the HN item page when null), `title`, `created_at`; arXiv Atom as Atom with the `abs` link.
- Keep entries matching a keyword (title + summary, case-insensitive substring) when the source has keywords; newer than 7 days on a first poll; at most 10 per poll, newest first.
- Insert as `ingest_items` (origin `source`, `source_id`, `title`, `feed_summary`) with `INSERT … ON CONFLICT (canonical_url) DO NOTHING`.
- Success: `last_polled_at = now`, `last_error` null, `consecutive_failures` 0. Failure: `last_polled_at = now`, `last_error`, `consecutive_failures + 1`; the run continues with the next source.

Volume estimate: ~20–40 new items per day after keyword filters, inside #9's default 20 items per 6-hour run.

## 4. Feed text fallback

In `run_once`, when extraction yields under 200 characters (or the content type is unsupported) and the item has a `feed_summary` of ≥ 200 characters, the summary becomes the `article_text` data block and the content hash is computed from it. The title data block comes from the feed when the page has none. Everything stays inside data blocks (SEC-01).

## 5. Weekly digest (FR-21)

On a run whose `now` falls in an ISO week (Europe/Vilnius, the same zone as Edgar's phone) with no digest lesson yet for the previous week, write one `text` lesson in topic `news` (created as in #9 if missing): title `Skipped in 2026-W49`, body a Markdown list of the previous ISO week's `skipped` items ordered by relevance desc then `processed_at` (`- [title](url) — 5/10: reason`, duplicates and "already a lesson" left out), at most 100 entries, status `inbox`, no cards, `seed_key` null. It is identified by a new nullable unique column `lessons.digest_week` (e.g. `2026-W49`) so a second run that week writes nothing. No week with skipped items → no lesson. The body is our own text built from stored fields; titles and reasons are Markdown-escaped (`[`, `]`, `(`, `)`, `*`, `_`, backticks) so a feed title cannot inject links.
