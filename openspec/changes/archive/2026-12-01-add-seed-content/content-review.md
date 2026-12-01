# Content review: Phase 1 seed (FR-17)

**Summary:** 14 lessons, 84 cards reviewed on 2026-12-01. **9 PASS, 5 FIX** (03, 04, 07, 09, 10). The 5 FIX lessons have 6 required fixes between them; they change 2 cards, and the rest are body text. No card is unanswerable from its own lesson, and every MCQ has exactly one defensible answer. `python3 -m learn_backend.seeding check seed/phase1` → `ok: 1 topic, 14 lessons, 84 cards`. Every ```` ```python ```` fence parses. The runnable ones (02, 10, 11, 12) give the outputs stated in the text: 240000; 0.036 vs 0.009; 0.707.

**Method and limits.** The reviewer did not write this content. The `platform.claude.com` docs could not be fetched directly: the sandbox proxy returned 403, and WebFetch needed an approval that nobody answered. Anthropic facts were therefore checked with web searches that return excerpts of the official pages (`platform.claude.com/docs/...`), and each fix cites those pages. OpenAI facts were checked the same way against `developers.openai.com` and `help.openai.com`, plus the `openai-python` README text. Pydantic facts were checked by running Pydantic 2.13.5 locally. Where a check rests only on third-party pages, it says so.

Columns: (a) accurate as of late 2026 against the source and other primary docs; (b) every card answerable from its own lesson; (c) MCQ distractors plausible, exactly one correct option.

| Lesson | (a) | (b) | (c) | Verdict | Issues |
|---|---|---|---|---|---|
| 01 tokens | pass | pass | pass | **PASS** | 4 chars / ¾ word / "You miss 100%…" = 11 tokens confirmed on the OpenAI help page. The page also says splitting is language-dependent and that a higher token-to-char ratio costs more, which supports the Lithuanian claim. Lithuanian specifically was not measured: the claim is the general mechanism, which is fine. `count_tokens` endpoint and `input_tokens` are correct. |
| 02 context windows | pass | pass | pass | **PASS** | Current Claude models: 1M context, 128K max output (300K on Batch, beta); Haiku 4.5 is 200K / 64K. "200k to 1M+" and "up to around 128k" hold. The 240,000 arithmetic is verified. |
| 03 sampling | **fail** | pass | pass | **FIX** | API version 2026-10-21 (sent by default by the new SDKs) rejects `temperature`/`top_p`/`top_k` on every model, even at default values. The lesson only describes the 2023-06-01 behaviour (fix 1). OpenAI `max_output_tokens`/`max_completion_tokens`, the stop sequence not being returned, and the `stop_reason`/`finish_reason` values are correct. |
| 04 prompt structure | **fail** | pass | pass | **FIX** | "Only `user` and `assistant` roles in `messages`" is out of date: several current Claude models accept `role: "system"` messages mid-conversation (fix 2). Prefill → 400 from Claude 4.6 on is confirmed by the Anthropic errors page. |
| 05 few-shot & XML | pass | pass | pass | **PASS** | "Include 3–5 examples", relevant/diverse/`<example>` tags confirmed on Anthropic's prompting best-practices page. `html.escape` example is correct. |
| 06 structured output | pass | pass | pass | **PASS** | `output_config.format` with `type: "json_schema"` confirmed (GA; the old top-level `output_format` returns 400 on Sonnet 5.5). Unsupported `minimum`/`maximum`/`minLength`/`maxLength`/recursive schemas confirmed. The SDK helpers strip constraints into descriptions. Enum-capitalization caveat confirmed. OpenAI "all fields must be required, emulate optional with null" confirmed. |
| 07 tool use | **fail** | pass | pass | **FIX** | `tool_choice` `any` and a named tool return 400 on Claude Sonnet 5.5 / Opus 5.5 / Fable 5.1. The lesson presents forcing as generally available and as a structured-output technique (fix 3). "Newest OpenAI models require the Responses API for tool calling" is confirmed on the function-calling guide. `is_error`, `any` vs `required` and the shapes are correct. |
| 08 streaming | pass | pass | pass | **PASS** | Event sequence, cumulative `message_delta` usage, `stream_options.include_usage`, `response.output_text.delta` / `response.completed` and `X-Accel-Buffering: no` are correct. "SDKs … do not retry [mid-stream errors]" was not found stated on a doc page. It is consistent with the SDKs, which retry only the initial request; it is not a required fix. |
| 09 errors & retries | **fail** | pass | pass | **FIX** | The prose, Key points and a card say only 429/5xx/529/network errors are worth retrying, but the code retries 408 and 409 too, as both official SDKs do. The lesson contradicts itself (fix 4). SDK default of 2 retries is confirmed for both SDKs. Spend-cap 429 with no `retry-after` and `error.details.error_code` is confirmed. A spend limit you set yourself returns 400 on Anthropic (optional fix 5). |
| 10 latency & cost | **fail** | pass | pass | **FIX** | "Output/input ratio around four to five" understates current list prices, where ratios are 5–6× (fix 6). Cache 1.25×/2×/0.1× (0.05× on Opus/Sonnet 5.5), 5-min refresh, top-level automatic caching, 4 breakpoints, tools→system→messages, a few-hundred-to-thousands minimum (512 on newest), OpenAI ≥1,024 automatic and batch 50 % / 24 h are all confirmed. |
| 11 embeddings | pass | pass | pass | **PASS** | text-embedding-3 1,536/3,072 dims; unit-normalized by default (also after `dimensions`). pgvector `<=>`/`<->`/`<#>` are correct. The 614 MB arithmetic is correct. |
| 12 model evals | pass | pass | pass | **PASS** | Anthropic's develop-tests guidance (volume with automated grading over fewer hand-graded cases; code > LLM > human) is reflected correctly. Harness code is correct. |
| 13 API client checklist | pass | pass | pass | **PASS** | OWASP published a 2026 edition (Aug 2026). Prompt injection is still LLM01, and Unbounded Consumption is still on the list (now LLM06:2026). The mitigations listed match LLM01. |
| 14 project brief | pass | pass | pass | **PASS** | Pydantic 2.13.5: `Decimal` → `anyOf[number, string(pattern)]`; `date` → `{"type":"string","format":"date"}`. `date` is a supported string format in both OpenAI strict mode and Anthropic structured outputs. Required-but-nullable fits both. |

Author's uncertain list, checked first:

- **03:** confirmed with one change (fix 1). The brief's "Python SDK v1.0 removed those params" is **wrong**, and it is not in the lesson text, so keep it out. The Anthropic release notes list **Python SDK 2.0.0** and TypeScript SDK 1.0.0 as the first versions to send API version 2026-10-21. OpenAI reasoning models: they accept defaults only, except that GPT-5.1+ accept `temperature`/`top_p` when reasoning effort is `none`. "Generally" covers this.
- **04/05 prefill:** confirmed.
- **06 `output_config.format`:** confirmed.
- **07:** Responses-only tool calling, `is_error` and `any`/`required` confirmed; forced tool use needs a caveat (fix 3).
- **08:** confirmed.
- **09:** retries 2, `insufficient_quota`, and 408/409 in the SDK retry list confirmed; the lesson is internally inconsistent (fix 4).
- **10:** ≥1,024 and batch confirmed; the price ratio needs changing (fix 6). The "Anthropic rate limits count output tokens actually generated" claim does not appear in any lesson; nothing to check.
- **02:** confirmed.
- **14:** confirmed.
- **01:** mechanism confirmed by OpenAI's own help page; no Lithuanian-specific measurement in a primary source.

## Required fixes

1. **`backend/seed/phase1/03-sampling.md`, line 21 (body) and line 94 (card `sampling-400`, `Why:`)**
   - Wrong (l. 21): "As of late 2026, many current models no longer accept custom sampling values. Anthropic's newer models return a 400 error when `temperature`, `top_p` or `top_k` is set to a non-default value, and OpenAI's reasoning models generally accept only the defaults."
   - Corrected: "As of late 2026, many current models no longer accept custom sampling values. On Anthropic's API, Claude 4.7 and later models return a 400 error when `temperature`, `top_p` or `top_k` is set to a non-default value, and with API version 2026-10-21 (the default in the current SDKs) sending these parameters at all returns a 400, on every model. OpenAI's reasoning models generally accept only the defaults (some accept them only with reasoning turned off)."
   - Also line 13: change "Anthropic's API takes 0–1 with a default of 1" to "Anthropic's API took 0–1 with a default of 1 (removed in API version 2026-10-21, as of late 2026)".
   - Wrong (l. 94): "Why: True of Anthropic's newer models and OpenAI's reasoning models as of late 2026."
   - Corrected: "Why: True of Anthropic's newer models and OpenAI's reasoning models as of late 2026; Anthropic's 2026-10-21 API version rejects the parameters entirely."
   - Sources: https://platform.claude.com/docs/en/api/migration-2026-10-21 , https://platform.claude.com/docs/en/release-notes/overview (Oct 21, 2026 entry), https://platform.claude.com/docs/en/models/sonnet-5-5/overview

2. **`backend/seed/phase1/04-prompt-structure.md`, line 18 (body), line 63 (Key points) and line 73 (card `anthropic-system`, `Why:`)**
   - Wrong (l. 18): "Anthropic's Messages API has a top-level `system` parameter and only `user` and `assistant` roles in `messages`."
   - Corrected: "Anthropic's Messages API has a top-level `system` parameter, and `messages` holds the `user` and `assistant` turns; as of late 2026 some newer Claude models also accept a `system`-role message partway through the conversation, to add instructions without invalidating the cached prefix."
   - Line 63: keep, appending "(plus mid-conversation `system` messages on some newer models, as of late 2026)" after "top-level `system` parameter".
   - Wrong (l. 73): "Why: The messages list holds only user and assistant turns."
   - Corrected: "Why: The messages list holds the user and assistant turns; some newer models also accept mid-conversation system messages (as of late 2026)."
   - The card answer ("The top-level system parameter") stays correct.
   - Optional, same file, line 58: "Starting with Claude 4.6 models, prefilling the last assistant turn returns a 400 error." Consider adding "(as of late 2026)". The volatile-fact regex does not catch "Claude 4.6", because it has no hyphen.
   - Sources: https://platform.claude.com/docs/en/build-with-claude/mid-conversation-system-messages , https://platform.claude.com/docs/en/build-with-claude/working-with-messages , https://platform.claude.com/docs/en/api/errors (prefill check)

3. **`backend/seed/phase1/07-tool-use.md`, line 75**
   - Wrong: "`tool_choice` decides whether the model may, must or must not call tools: `auto` (its choice), \"must call some tool\" (Anthropic `any`, OpenAI `required`), a specific named tool, or `none`. Forcing a specific tool is also a way to get structured data out, though structured outputs are the more direct route today."
   - Corrected: "`tool_choice` decides whether the model may, must or must not call tools: `auto` (its choice), \"must call some tool\" (Anthropic `any`, OpenAI `required`), a specific named tool, or `none`. Forcing is not universal: as of late 2026 Anthropic's newest models reject `any` and named-tool choices with a 400 and support only `auto` and `none`, so prefer `auto` with a strict tool schema, or structured outputs, when you need guaranteed structured data."
   - No card tests `tool_choice`, so no card change.
   - Sources: https://platform.claude.com/docs/en/models/sonnet-5-5/whats-new-sonnet-5-5 (section "Forced tool use is not supported"), https://platform.claude.com/docs/en/models/sonnet-5-5/migration-guide

4. **`backend/seed/phase1/09-errors-and-retries.md`, line 22 (body), line 77 (Key points) and line 88 (card `retry-400`, `Why:`).** The code on line 42 retries `{408, 409, 429, 500, 502, 503, 504, 529}`, but the text says only 429/5xx/529/network errors are retryable.
   - Wrong (l. 22): "Connection errors and client-side timeouts are retryable too."
   - Corrected: "Connection errors and client-side timeouts are retryable too, and so are 408 (request timeout) and 409 (conflict), which the official SDKs also retry."
   - Wrong (l. 77): "Retry 429, 5xx, 529 and network errors with backoff; never retry 400/401/403/404/413."
   - Corrected: "Retry 408, 409, 429, 5xx, 529 and network errors with backoff; never retry 400/401/403/404/413."
   - Wrong (l. 88): "Why: The same request fails the same way; only 429, 5xx, 529 and network errors are worth retrying."
   - Corrected: "Why: The same request fails the same way; retry only 408, 409, 429, 5xx, 529 and network errors."
   - Sources: https://platform.claude.com/docs/en/api/errors (SDKs retry transient failures twice by default), openai-python README "Retries" section (connection errors, 408, 409, 429, >=500; 2 times by default)

5. **`backend/seed/phase1/09-errors-and-retries.md`, line 24** (accuracy refinement; optional but recommended)
   - Current: "A 429 because you exhausted a monthly spend cap or prepaid quota will fail until someone changes billing: Anthropic marks it with an error code and sends no `retry-after` header, and OpenAI returns an `insufficient_quota` error."
   - Corrected: "A 429 because you exhausted a monthly spend cap or prepaid quota will fail until someone changes billing: Anthropic marks a usage-tier spend-cap 429 with an error code (`error.details.error_code`) and sends no `retry-after` header (a spend limit you set yourself returns a 400 instead), and OpenAI returns an `insufficient_quota` error."
   - Source: https://platform.claude.com/docs/en/api/rate-limits (spend cap section: `enforced_spend_limit_reached`, no `retry-after`), https://platform.claude.com/docs/en/api/errors

6. **`backend/seed/phase1/10-latency-and-cost.md`, line 14**
   - Wrong: "Output tokens are usually priced several times higher than input tokens (as of late 2026, a ratio around four to five is common)"
   - Corrected: "Output tokens are usually priced several times higher than input tokens (as of late 2026, a ratio of about five to six is common)"
   - Checked: Anthropic's current models are all 5× (e.g. $4/$20, $2/$10). OpenAI's current list is 5× to 6× ($10/$50, $5/$30, $2/$12, $0.20/$1.20). No card states the ratio, so no card change.
   - Sources: https://platform.claude.com/docs/en/models/opus-5-5/overview (model comparison table), https://developers.openai.com/api/docs/pricing

## Not verified / notes (no fix required)

- **08, line 56:** "SDKs turn that into an exception, but do not retry it for you." **UNVERIFIED** against a doc sentence. I searched the Anthropic streaming and errors pages: they say mid-stream errors "don't follow these standard mechanisms" but do not mention SDK retries. It is consistent with how the SDKs retry (initial request only). If you want to be strictly safe, soften it to "SDKs turn that into an exception; their automatic retries cover the initial request, not a stream that already started". The `error-after-200` card does not depend on the exact wording.
- **10, line 44:** third-party pages (not confirmed on OpenAI's own guide) report that OpenAI's GPT-5.6+ models add explicit cache breakpoints and bill cache writes, and OpenAI's pricing page now has a "Cache writes" column. The lesson's claim (automatic caching above about 1,024 tokens, `cached_tokens` in `usage`) is still true. Consider adding "(some newer OpenAI models also bill cache writes, as of late 2026)" once it has been checked on https://developers.openai.com/api/docs/guides/prompt-caching .
- **03, line 25:** "a generous cap costs nothing by itself" is true for billing. On OpenAI, `max_tokens` also counts towards the rate-limit token estimate. This is a nit; no card is affected.
- **09, code line 58:** `float(retry_after)` would raise if a server sent an HTTP-date. Anthropic and OpenAI send seconds, so this is fine for the lesson.
