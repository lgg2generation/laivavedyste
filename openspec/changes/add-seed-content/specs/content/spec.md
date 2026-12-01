## ADDED Requirements

### Requirement: FR-17 Seed content imported active without review
The repository SHALL hold Phase 1 of the AI Engineer Learning Plan ("LLM fundamentals and API engineering") as seed files under `backend/seed/phase1/`: 12–15 `text` lessons and 70–90 cards of types `recall` and `multiple_choice`, every card belonging to one lesson. A stdlib-only validator (`python3 -m learn_backend.seeding check <dir>`) SHALL apply the API's lesson and card rules plus the seed rules in `design.md`, report every error as `<path>:<line>: <message>`, and exit 0 when the set is valid, 1 on content errors and 2 on usage errors. An import command (`python -m learn_backend.seeding import <dir> [--dry-run]`) SHALL validate first and write nothing if validation fails; it SHALL then create or update topics, lessons and cards in one transaction, matching rows by stable seed keys, creating new lessons with status `active`. Re-importing MUST NOT create duplicate rows and MUST NOT change a card's FSRS state, any `reviews` row, or the status of an existing lesson. `--dry-run` MUST leave the database unchanged.

#### Scenario: The Phase 1 seed is valid and within its volume
- **WHEN** `python3 -m learn_backend.seeding check seed/phase1` is run in `backend/` with only the standard library available
- **THEN** it exits 0, and the loaded set has one topic of kind `phase`, 12–15 lessons all of type `text`, 70–90 cards, every lesson 3–8 cards, and a `multiple_choice` share between 10 % and 35 %

#### Scenario: A malformed card fails with its file and line
- **WHEN** the validator runs on a fixture folder whose `02-context.md` has, on line 31, an `mcq` card whose `[x]` option is missing, and on line 40 a recall card whose `A:` line is empty
- **THEN** it exits 1 and prints a line starting `02-context.md:31:` (path as given) naming the card key and the answer, and a line starting `02-context.md:40:` naming the answer, and prints nothing else for the valid lessons

#### Scenario: The API's rules apply to seed files
- **WHEN** the validator runs on fixture folders that contain, respectively, a lesson with an empty body, a lesson title of 201 characters, an `mcq` card with seven options, and a lesson key that does not match its file name
- **THEN** each run exits 1 with a `path:line:` message naming `body_md`, `title`, `options` or `key`, and the same inputs passed to `content_rules.lesson_errors` / `card_errors` (for the first three) return a non-empty error list

#### Scenario: Seed rules stricter than the API
- **WHEN** the validator runs on fixture lessons with a recall answer of 61 characters, two cards with the same key, a lesson with two cards, and a body link to `http://example.com`
- **THEN** it exits 1 with one `path:line:` error for each, and the same lessons fixed (answer of 60 characters, distinct keys, three cards, `https://` link) make it exit 0

#### Scenario: GitHub annotation output
- **WHEN** the validator runs with `--format github` on the fixture with the missing `[x]` option
- **THEN** it exits 1 and prints `::error file=<path to 02-context.md>,line=31::` followed by the message

#### Scenario: Usage errors
- **WHEN** `check` or `import` is given a directory that does not exist, or an existing directory without `seed.json`
- **THEN** for a missing directory both exit 2 with a message naming the path; for a missing manifest both exit 1 with a line starting `<dir>/seed.json:0:`

#### Scenario: Import creates active lessons in seed order
- **WHEN** `import_seed` runs on an empty database with a valid fixture set of 1 topic, 3 lessons (files `01-`, `02-`, `03-`) and 10 cards
- **THEN** the session holds exactly 1 topic, 3 lessons all with status `active` and positions 1, 2, 3, and 10 cards each linked to the lesson of the file it was written in, with `state` `new`, `reps` 0 and a non-null `seed_key`; the report counts 1, 3 and 10 created

#### Scenario: Imported lessons are listed active and in order by the API
- **WHEN** the fixture set is imported and committed, then `GET /lessons?status=active&topic_id=<topic>` is called
- **THEN** the response is 200 with the three lessons in file order, each with `"status": "active"` and its `position`, and no `seed_key` field appears in the body

#### Scenario: Re-import creates no duplicates and changes nothing
- **WHEN** the same valid set is imported twice
- **THEN** the row counts of `topics`, `lessons` and `cards` after the second run equal those after the first, the second report counts 0 created and 0 updated, and every row's `updated_at` is unchanged

#### Scenario: Re-import applies edits and keeps progress
- **WHEN** a set is imported, a card is given `stability` 5.0, `reps` 2, `state` `review` and one `reviews` row, its lesson is set to `archived`, and the set is re-imported with that card's `A:` line and that lesson's title changed
- **THEN** the card has the new answer with `stability` 5.0, `reps` 2, `state` `review` and its `reviews` row unchanged; the lesson has the new title and is still `archived`; the report counts 1 lesson and 1 card updated and no rows created

#### Scenario: Rows removed from the files are reported, not deleted
- **WHEN** a set is imported and then re-imported with one card block removed from its lesson file
- **THEN** that card row still exists, the report lists its seed key as not in seed, and the command exits 0

#### Scenario: A type change aborts the whole import
- **WHEN** a set is imported and then re-imported with one lesson's title edited and one existing card changed from `recall` to `mcq`
- **THEN** the `import` command exits 1 with a message naming the card's seed key and `type`, and after it returns the lesson's title and the card's type in the database are the original ones

#### Scenario: Validation failure writes nothing
- **WHEN** `import` is run on a folder that fails validation
- **THEN** it exits 1, prints the same `path:line:` errors as `check`, and the `topics`, `lessons` and `cards` row counts are unchanged

#### Scenario: Dry run writes nothing
- **WHEN** `import --dry-run` is run on a valid set against an empty database
- **THEN** it exits 0, its output starts with `dry run: nothing written` and shows 1 topic, 3 lessons and 10 cards to create, and the `topics`, `lessons` and `cards` tables are still empty afterwards

#### Scenario: Missing database configuration
- **WHEN** `import` is run on a valid set with `DATABASE_URL` unset
- **THEN** it exits 2 with a message naming `DATABASE_URL`, and no connection is attempted

#### Scenario: Lesson position is read-only through the API
- **WHEN** `POST /lessons` or `PATCH /lessons/{id}` is sent with `"position": 3`
- **THEN** the response is 422 and, for the PATCH, `GET /lessons/{id}` returns the original `position`
