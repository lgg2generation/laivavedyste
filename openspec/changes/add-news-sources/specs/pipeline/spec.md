## ADDED Requirements

### Requirement: FR-19 News sources: poll feeds, Hacker News, arXiv, GitHub releases and YouTube channels and queue new items
The backend SHALL keep its news sources in `backend/sources.json` (kinds `feed` for RSS 2.0/Atom including GitHub `releases.atom` and YouTube channel feeds, `hn`, `arxiv`) and the worker SHALL sync that file into the `sources` table at the start of every run, creating or updating rows by `slug` and disabling rows no longer in the file without deleting them. In every run, before processing items, the worker SHALL poll each enabled source whose `poll_interval_hours` (default 6) has passed since `last_polled_at`, through the safe fetcher (SEC-03), and queue its new entries as `ingest_items` with origin `source`, the source's id, the entry title and feed summary: only entries matching one of the source's keywords when it has keywords (required for `hn` and `arxiv`), only entries from the last 7 days on a source's first poll, at most 10 per source per poll, newest first, and never a second row for a canonical URL already queued. XML containing a `<!DOCTYPE` or `<!ENTITY` declaration MUST be rejected unparsed. A failing source SHALL record `last_error` and increment `consecutive_failures` without stopping the run. When an item's page yields under 200 characters of text and its feed summary has at least 200, the summary SHALL be used as the article text, still as a data block (SEC-01).

#### Scenario: RSS and Atom entries are parsed
- **WHEN** `parse_feed` is called on fixture `rss2.xml` (3 items) and `atom.xml` (2 entries, one with `link rel="alternate"` and one `rel="self"` link)
- **THEN** it returns 3 and 2 entries with the fixture's titles, links (the `alternate` link for Atom), publication times as aware UTC datetimes and summaries with tags stripped

#### Scenario: Entity declarations are refused
- **WHEN** `parse_feed` is called on a fixture containing `<!DOCTYPE lolz [<!ENTITY lol "lol">]>` before an otherwise valid RSS body
- **THEN** it raises `FeedError` with message `feed rejected: doctype` and returns no entries

#### Scenario: Hacker News keyword filter
- **WHEN** the `hn-front` source (keywords `llm`, `mcp`) is polled and the fake fetch returns fixture JSON with 5 hits, two of whose titles contain `LLM` or `MCP`, one of which has `url` null
- **THEN** exactly two `ingest_items` rows with origin `source` and that source's id are created; the null-url hit's row has URL `https://news.ycombinator.com/item?id=<objectID>`

#### Scenario: First poll takes only recent entries, at most 10
- **WHEN** a feed source that was never polled returns 30 entries at the clock time 2026-12-01T12:00Z, 15 of them published after 2026-11-24T12:00Z
- **THEN** 10 rows are created, the 10 newest of those 15, and `last_polled_at` is 2026-12-01T12:00Z

#### Scenario: Already queued URLs are not queued again
- **WHEN** an item with canonical URL `https://example.com/post` came from `POST /ingest`, and a feed returns an entry linking `https://example.com/post/?utm_source=rss`
- **THEN** no new row is created and the existing row keeps origin `webhook`

#### Scenario: Sources are polled only when due
- **WHEN** source A has `poll_interval_hours` 6 and `last_polled_at` 5 hours ago, source B has 24 and was polled 25 hours ago, and source C is disabled
- **THEN** one run calls the fake fetch only for B's URL

#### Scenario: A failing source does not stop the run
- **WHEN** source A's fetch raises `FetchError("http 503")` and source B returns a valid feed with one matching entry
- **THEN** A has `last_error` `http 503` and `consecutive_failures` 1, B's entry is queued, and the item loop of the same run still runs

#### Scenario: The sources file is synced
- **WHEN** the table holds sources `a` and `b`, and the file lists `a` with a new URL and a new source `c`
- **THEN** after the sync `a` has the new URL, `c` exists and is enabled, `b` still exists with `enabled` false, and its items keep their `source_id`

#### Scenario: The repository's sources file is valid
- **WHEN** `load_sources("backend/sources.json")` runs, and runs on fixtures with a duplicate slug, an `http://` URL, an `hn` source without keywords and `poll_interval_hours` 0
- **THEN** the repository file returns no errors, holds at least one source of each kind `feed`, `hn` and `arxiv`, and every URL is `https://`; each fixture returns an error naming its field

#### Scenario: Feed summary as fallback text
- **WHEN** a source item's page extracts to 50 characters and its `feed_summary` has 400 characters, and the FakeProvider scores it 3
- **THEN** the score call's `article_text` data block holds the feed summary, and the item is `skipped` with `relevance` 3

### Requirement: FR-20 Weekly digest of skipped items in the inbox
On the first worker run of each ISO week (in `Europe/Vilnius`), the worker SHALL create one `inbox` `text` lesson in topic `news`, titled `Skipped in <YYYY-Www>` for the previous ISO week, whose body lists that week's `skipped` items other than duplicates and "already a lesson", ordered by relevance descending, each as a Markdown link with its score and reason, with Markdown control characters in titles and reasons escaped, at most 100 entries, without cards and without any model call. It MUST NOT create a second digest for the same week, and SHALL create none for a week without such items.

#### Scenario: Monday's run writes last week's digest
- **WHEN** the clock is 2026-12-07T06:00Z (Monday of 2026-W50), three items were skipped during 2026-W49 with relevance 5, 2 and 4 and one as `duplicate of …`, and the worker runs twice that day
- **THEN** exactly one lesson titled `Skipped in 2026-W49` exists with status `inbox`, topic `news`, no cards, and a body listing the three scored items in the order 5, 4, 2 and not the duplicate; `GET /inbox` lists it with `ingest` null; the FakeProvider recorded no call for it

#### Scenario: No skipped items, no digest
- **WHEN** nothing was skipped during the previous ISO week and the first run of the week happens
- **THEN** no lesson titled `Skipped in …` is created

#### Scenario: Feed titles cannot inject Markdown
- **WHEN** `digest_markdown` is given an item titled `[click](http://evil.example)` with URL `https://example.com/a`
- **THEN** the line's only link target is `https://example.com/a` and the title appears with its brackets and parentheses escaped
