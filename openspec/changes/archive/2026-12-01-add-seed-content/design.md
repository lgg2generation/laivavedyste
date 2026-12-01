# Design: add-seed-content

## Layout

```
backend/
  seed/phase1/
    seed.json                     manifest: set name + topics
    01-tokens.md … 14-project-structured-extractor.md
  src/learn_backend/
    content_rules.py              + API length limits as constants (moved from schemas.py)
    seeding/
      __init__.py
      format.py                   stdlib: parse + validate → SeedSet | SeedError list
      importer.py                 SQLAlchemy: import_seed(session, seed_set, dry_run) → ImportReport
      __main__.py                 CLI: check | import; imports importer lazily (check stays stdlib)
  alembic/versions/0002_seed_keys.py
  tests/unit/test_fr17_seed_format.py  tests/unit/test_fr17_phase1_content.py
  tests/unit/fixtures/seed/<case>/
  tests/db/test_fr17_import.py  tests/api/test_fr17_seeded_lessons.py
```

The module is `seeding` (not `seed`) so it cannot be confused with the `backend/seed/` data folder. `format.py` and `__main__.py` import nothing outside the stdlib and `learn_backend.content_rules`, so `python3 -m learn_backend.seeding check seed/phase1` runs in the sandbox with `PYTHONPATH=src` and no installed packages.

## Decision 1: write through the DB layer, not the HTTP API

The importer runs inside the backend package with a SQLAlchemy session.

| | DB layer (chosen) | HTTP API with a device token |
|---|---|---|
| All-or-nothing | One transaction; any error rolls everything back | ~100 requests; a failure halfway leaves a partial seed that needs cleanup |
| Stable keys | Can match on `seed_key`, a column the API does not expose | Would have to expose `seed_key` (or match on titles/prompts, which change when content is edited) |
| Same rules as the API | Yes: `content_rules.lesson_errors` / `card_errors` and the shared limits, applied by the validator before any write | Yes, by construction |
| Credentials | None beyond `DATABASE_URL`, already in the container's env | A token minted for a script and kept somewhere; one more secret |
| Where it runs | `docker compose exec api python -m learn_backend.seeding import seed/phase1` on the mini PC | Anywhere on the tailnet |

Atomicity and stable keys decide it. The cost — the importer bypasses the routers — is covered by running the same rule functions in the validator, which the importer calls first, and by the DB's own checks. The API's length limits currently live as Pydantic `Annotated` types in `schemas.py`; they move to constants in `content_rules.py` (`MAX_TITLE`, `MAX_BODY_MD`, `MAX_CARD_TEXT`, `MAX_OPTION`), which `schemas.py` imports, so validator and API share one source.

## Decision 2: Markdown lesson files with a line-based card block

One JSON file would force lesson bodies (multi-line Markdown with code fences) into escaped strings, and `json` gives no line numbers for semantic errors (e.g. an answer not among the options). Instead each lesson is a Markdown file the validator parses line by line, so every error carries the exact line.

### `seed.json`

```json
{
  "set": "phase1",
  "topics": [
    {"slug": "phase-1", "name": "Phase 1: LLM fundamentals and API engineering", "kind": "phase", "position": 1}
  ]
}
```

`set` matches `^[a-z0-9]+(-[a-z0-9]+)*$` and namespaces seed keys. Topics follow the API's topic rules (slug format, name 1–120, kind `phase`|`tag`, position ≥ 0). Phase 1 uses one topic of kind `phase`: a lesson belongs to exactly one topic, and the phase is the unit the plan works in; the eleven subjects become lessons in order.

### Lesson file `NN-<lesson-key>.md`

```markdown
---
key: sampling
topic: phase-1
title: Sampling: temperature, top-p, max tokens, stop
source: https://docs.anthropic.com/en/api/messages
---
# Sampling

Body in Markdown … code fences allowed …

<!-- cards -->

### recall temperature-zero
Q: What does temperature 0 make the model do at each step?
A: Pick the most likely token
Why: Greedy decoding; output can still vary slightly between runs.

### mcq top-p-meaning
Q: top_p = 0.9 means the model samples from…
- [ ] the 90 most likely tokens
- [x] the smallest set of tokens whose probabilities sum to 0.9
- [ ] tokens with probability above 0.9
Why: Nucleus sampling.
```

Rules:

- File name `NN-<key>.md`, `NN` two digits, unique; lessons are ordered by `NN` and `position = NN`. Other files in the folder (besides `seed.json`) are an error, so a stray file is not silently skipped.
- Front matter between the first two `---` lines, `name: value` per line. Required: `key` (slug format, equals the file-name key), `topic` (a slug in `seed.json`), `title` (1 to `content_rules.MAX_TITLE` chars), `source` (→ `source_url`, `https://`; the primary documentation the lesson is checked against). Optional: `type` (default `text`), `media`, `start`, `end` (for non-text types; Phase 1 does not use them). Unknown names are an error.
- Body = everything up to the first line that is exactly `<!-- cards -->` outside a code fence. Required and non-empty for `text` (via `lesson_errors`).
- Cards: each starts with `### recall <card-key>` or `### mcq <card-key>`. Lines `Q:` (prompt), `A:` (recall answer), `- [x] ` / `- [ ] ` (MCQ options; the `[x]` option is the answer), `Why:` (explanation, optional). Each value is one line. Blank lines are ignored; any other line inside the card block is an error. `mcq` maps to type `multiple_choice`.

### Keys

- Lesson `seed_key` = `<set>/<lesson-key>`, e.g. `phase1/sampling`. Card `seed_key` = `<set>/<lesson-key>/<card-key>`.
- Keys are what make the import idempotent. Renaming a key is a delete plus a create (the old row is reported as not in the seed, and its review history stays with it), so content edits change text, not keys.

## Validation (stdlib)

`load_seed(path)` returns `(SeedSet | None, list[SeedError])`; `SeedSet` is `None` when there is any error. `SeedError(path, line, message)` prints as `backend/seed/phase1/03-sampling.md:42: card top-p-meaning: answer must be one of the options` (path relative to the working directory; line 0 for whole-file problems such as a missing `seed.json`). The validator reports every error it finds, not only the first.

Checks:

1. **Structure**: the format rules above; `seed.json` must parse (a JSON syntax error reports `json`'s line).
2. **API rules**: `content_rules.lesson_errors` on each lesson's fields and `card_errors` on each card, plus the shared length limits; each `(field, message)` becomes an error on the line of that field (front-matter line, `Q:`/`A:` line, first option line).
3. **Seed rules** (stricter than the API):
   - keys unique (lesson keys in the set; card keys in the lesson); card prompts unique in the set;
   - each lesson has 3–8 cards;
   - recall answers ≤ 60 characters (typed on a phone);
   - MCQ: 3–5 options, exactly one `[x]`, each option ≤ 120 characters;
   - `text` lesson prose (words outside code fences) 300–1100 words, about a 2–5 minute read;
   - every lesson has a `source`; every Markdown link in a body and every `source` is `https://`.
4. **Phase 1 checks** are not validator rules (other sets may differ). `tests/unit/test_fr17_phase1_content.py` asserts on the real set: 12–15 lessons, 70–90 cards, `multiple_choice` share 10–35 %, all `text`; every body has a `## Key points` heading; every ```` ```python ```` fence parses with `ast.parse`; and every unit of a body (each blank-line separated prose paragraph and each whole fenced code block) and every card (prompt + answer + options + explanation) that matches a volatile-fact pattern also contains `as of late 2026`. Patterns (case-insensitive): `\$\d`, `per (1M|million) (input |output )?tokens`, `/\s?MTok`, `claude[ -]([a-z]+[ -])?\d`, `(sonnet|opus|haiku|fable|mythos)[ -]\d`, `gpt[ -]\d`, `gemini[ -]\d`, `llama[ -]?\d`, `mistral[ -]([a-z]+[ -])?\d`, `\bo\d\b`, `embedding-\d`. The pattern function is tested on fixture strings so it can fail.

CLI: `python3 -m learn_backend.seeding check <dir> [--format text|github]`. Exit 0 = valid (prints `ok: 1 topic, 14 lessons, 84 cards`), 1 = content errors (one line per error on stdout; a missing `seed.json` is a content error at `<dir>/seed.json:0:`), 2 = usage error (directory does not exist, bad arguments). `--format github` prints each error as `::error file=<path>,line=<n>::<message>` with the escaping rules of `scripts/junit_annotations.py`.

## Import

`import_seed(session, seed_set, dry_run=False) -> ImportReport` runs inside the caller's transaction and never commits.

1. **Topics** by `slug`: create, or update `name`, `kind`, `position` if they differ. A topic with that slug created by hand is adopted.
2. **Lessons** by `seed_key`: create with `status = active`, `position = NN`, the topic's id; or update `title`, `body_md`, `source_url`, media fields, `position`, `topic_id` when they differ. `status` is set only on create, so a seeded lesson Edgar archived stays archived. A `type` that differs from the stored row is an error (type is immutable, as in the API).
3. **Cards** by `seed_key`: create (FSRS columns take their defaults: `new`, due now); or update `prompt`, `answer`, `options`, `explanation` when they differ. FSRS columns and `reviews` are never written. A differing `type` is an error. A card whose lesson changed is out of scope: card keys include the lesson key.
4. Rows with a `seed_key` under this set's prefix that are no longer in the files are listed in the report as `not in seed` and left alone.

Each stored row is compared field by field and only written when something changed, so a re-import of unchanged files reports zero updates and leaves `updated_at` alone.

`ImportReport` holds per-kind counts (`created`, `updated`, `unchanged`), the `not in seed` keys and any errors. Any error raises `SeedImportError`; the CLI then rolls back.

CLI: `python -m learn_backend.seeding import <dir> [--dry-run]`. It runs the validator first (exit 1 with the same `path:line:` output and no database connection at all if it fails), reads `DATABASE_URL` from the environment (only that variable — the import needs no `API_TOKENS`; exit 2 naming the variable if missing or empty, never printing its value), runs `import_seed` in one transaction, prints the report, then commits — or rolls back for `--dry-run` (output starts with `dry run: nothing written`). Exit 1 on `SeedImportError` after rollback. Signature: `main(argv, env=None, connect=None) -> int`; `env` defaults to `os.environ`, `connect(database_url)` defaults to building an engine and session factory (`db.make_engine` + `db.make_session_factory`). The `DATABASE_URL` check happens before `connect` is called. DB tests pass `env={"DATABASE_URL": "test"}` and a `connect` returning a factory bound to the test's connection.

## Schema: Alembic `0002_seed_keys`

| Table | Column | Type |
|---|---|---|
| `lessons` | `position` | int not null default 0, check ≥ 0 |
| `lessons` | `seed_key` | text null, unique |
| `cards` | `seed_key` | text null, unique |

`downgrade()` drops the three columns and their constraints; CI's up → down → up covers it, and `test_fr04_schema.py`'s drift check covers the models. `LessonOut` gains `position`; `LessonCreate`/`LessonUpdate` do not, so writing it through the API stays a 422 (`extra="forbid"`). `GET /lessons` orders by `position, created_at, id`. `seed_key` is not in any response.

**Position of API-created lessons (FR-03 MODIFIED, orchestrator's decision):** `POST /lessons` sets `position = COALESCE(MAX(position) over the topic's lessons, -1) + 1` in the same transaction as the insert, so inbox and shared lessons (#8, #9) sort after the seeded ones. Two concurrent creates may get the same position; `created_at, id` break the tie, which is fine for a single-user API. `PATCH` moving a lesson to another topic keeps its `position`. Existing rows get 0 from the migration default. The importer sets seed positions explicitly (`NN`) and is not affected.

Change #3 (`add-fsrs-sessions`) may add its own revision in parallel; whichever lands second sets its `down_revision` to the other's revision id at landing.

## Docker and CI

- `Dockerfile`: `COPY seed ./seed` after `src`, so the image carries the content and `docker compose exec api python -m learn_backend.seeding import seed/phase1` works from `WORKDIR /app`.
- `Backend tests` job, new step "Seed content" right after "Script tests" (it needs only the stdlib, so it runs before `uv sync` and reports content errors even when dependencies fail): `PYTHONPATH=src python3 -m learn_backend.seeding check seed/phase1 --format github`.

## Content rules (for the implementing agent and reviewers)

Phase 1, in this order (one lesson each unless noted; 14 lessons, ~6 cards each, ~84 cards):

1. Tokens and tokenization
2. Context windows and what they cost
3. Sampling: temperature, top-p, max tokens, stop sequences
4. Prompt structure: system prompt and roles
5. Few-shot examples and XML-tag structure
6. Structured output and JSON Schema
7. Tool use / function calling: the request–tool–result loop
8. Streaming responses
9. Errors, rate limits, retries and backoff
10. Latency and cost: prompt caching, batching, model choice
11. Embeddings basics
12. Comparing models with a small eval set
13. Putting it together: a Phase 1 API client checklist (how the pieces combine in one FastAPI service)
14. Project brief: a structured extractor with a multi-model comparison (goal, input/output schema, eval set of ~20 items, metrics: schema-valid rate, field accuracy, latency, cost; milestones; definition of done)

Quality rules:

- **Accurate and current as of late 2026.** No exact prices, rate-limit numbers or model version names presented as lasting facts; where a number helps, give an order of magnitude and say it was true "as of late 2026". Don't describe features as universal when only some providers have them.
- **Provider-neutral where possible.** Explain the concept first; when an API shape is shown, prefer plain HTTP/JSON or a small Python sketch, and name the provider when a detail is provider-specific (e.g. Anthropic `tool_use` blocks vs OpenAI `tool_calls`). Code examples use Python (Edgar's backend language) and must be syntactically valid.
- **Each lesson has at least two concrete examples** (a token count of a real sentence, a request body, a retry schedule, a cost calculation…). Written for a senior developer: no "what is an API" basics; aim at what changes when the API is an LLM.
- **2–5 minute read** (300–1100 words of prose), Markdown with `##` sections, ending with a short "Key points" list that the cards cover.
- **Cards test understanding, not trivia**: why and when ("Why does a lower temperature not guarantee identical outputs?"), consequences, trade-offs, and the one or two numbers worth knowing; no "which year…" or naming trivia. One fact per card. Recall answers are short enough to type on a phone (≤ 60 chars; the validator enforces it), with nuance in `Why:`. MCQ distractors are plausible mistakes, not jokes.
- Every card is answerable from its own lesson.

- Each lesson's `source` is primary documentation (a provider's docs, an RFC, a paper), `https://`.

**Content review.** After the content tasks, the orchestrator runs a fresh reviewer agent over `backend/seed/phase1/`. It writes `openspec/changes/add-seed-content/content-review.md`: one row per lesson with pass/fail for (a) accuracy as of late 2026 against the lesson's `source`, (b) every card answerable from its own lesson, (c) plausible MCQ distractors, and a note per failure. The implementer fixes every fail and the reviewer marks it pass before the CI-green task. `code-reviewer` still reviews the code.
