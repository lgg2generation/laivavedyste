---
key: latency-and-cost
topic: phase-1
title: Latency and cost: prompt caching, batching, model choice
source: https://platform.claude.com/docs/en/build-with-claude/prompt-caching
---
# Latency and cost: prompt caching, batching, model choice

Two formulas cover most of the economics of an LLM call:

- **Cost** ≈ input tokens × input price + output tokens × output price (reasoning tokens count as output).
- **Latency** ≈ time to first token + output tokens ÷ generation speed.

Output tokens are usually priced several times higher than input tokens (as of late 2026, a ratio of about five to six is common), and they are generated one at a time. So the cheapest, fastest tokens are the output tokens you never ask for: concise formats, a sensible `max_tokens`, no "explain your reasoning" unless you use it.

## A worked example

Take a hypothetical model priced at 3 USD per million input tokens and 15 USD per million output tokens, a typical mid-tier ratio as of late 2026 (check your provider's current price list). Each request sends a 10,000-token system prompt with instructions and examples, a 500-token question, and gets a 300-token answer:

```python
IN, OUT = 3 / 1_000_000, 15 / 1_000_000  # hypothetical prices per token (as of late 2026)
CACHE_READ = 0.1 * IN  # Anthropic's standard cache-read multiplier, as of late 2026

plain = 10_500 * IN + 300 * OUT
cached = 10_000 * CACHE_READ + 500 * IN + 300 * OUT
print(round(plain, 4), round(cached, 4))  # 0.036 vs 0.009 per request
```

The repeated prefix dominates the bill, and caching it cuts the cost per request by about three quarters.

## Prompt caching

Providers can reuse the work done on a prompt **prefix** they have seen recently. The prefix must be byte-identical, so order matters: put what never changes first (tools, system prompt, examples, long reference documents) and what changes last (the user's question, timestamps). One changed character early in the prompt invalidates everything after it.

Anthropic, as of late 2026:

- You mark cache points with `cache_control` on a content block (up to four breakpoints), or enable automatic caching with one top-level setting. The prefix order is tools → system → messages.
- The default lifetime is **5 minutes**, refreshed for free on every hit; a 1-hour lifetime is available.
- Writing to the cache costs 1.25× the base input price (2× for the 1-hour lifetime); reading costs about 0.1× (some newer models are cheaper still).
- Prompts shorter than a model-specific minimum (from a few hundred to a few thousand tokens) are not cached at all, without an error. If both `cache_creation_input_tokens` and `cache_read_input_tokens` in `usage` are 0, that is the usual reason.

The 5-minute write premium pays for itself on the **first** reuse: 1.25 + 0.1 = 1.35 units for two requests instead of 2. Caching also lowers time to first token, because the cached prefix doesn't need to be processed again.

OpenAI caches automatically for prompts above roughly 1,024 tokens (as of late 2026) and reports the hits as `cached_tokens` in `usage`. Other providers have their own variants. Whatever the provider, log the cached-token fields: a cache hit rate that silently drops to zero is a common, expensive bug.

## Batching

Most providers offer a **batch API**: you submit many requests at once and collect results later. As of late 2026 the typical deal is about 50 % off, with results guaranteed within 24 hours (often much sooner). It fits work nobody is waiting for: eval runs, backfills, nightly summaries, re-extracting a document archive. It does not fit interactive features.

## Model choice

Providers sell model tiers: small and fast, mid, and frontier. Price and latency differ by an order of magnitude or more between the ends. Practical rules:

- Start with the smallest model that passes your eval set, not the biggest one available.
- Route by difficulty: a cheap model for classification and extraction, a stronger one for hard reasoning, possibly with a fallback when the cheap one fails validation.
- Measure cost per **successful** task, not per request: a cheap model that needs two retries and a manual fix is not cheap.
- Reasoning settings (effort or thinking budgets) trade latency and output tokens for quality; set them per use case.

## Key points

- Cost is tokens × price per direction; output tokens are pricier and generated one by one, so short outputs save money and time.
- Caching needs a byte-identical prefix: stable content first, variable content last.
- Anthropic (as of late 2026): 5-minute default lifetime, writes 1.25×, reads about 0.1×, so caching pays off from the first reuse.
- Batch APIs trade latency for about half the price (as of late 2026).
- Pick the smallest model that passes your evals; compare cost per successful task.

<!-- cards -->

### recall cache-read-price
Q: Anthropic's standard cache-read price relative to base input price (as of late 2026)?
A: About 0.1× (a tenth)
Why: Writes cost 1.25× for the 5-minute lifetime, 2× for 1 hour; some newer models read even cheaper.

### recall cache-prefix-order
Q: Where must content sit in the prompt to be cacheable across requests?
A: In the stable prefix, before anything that varies
Why: Caching matches a byte-identical prefix; one early change invalidates the rest.

### mcq cache-lifetime
Q: Default lifetime of an Anthropic prompt-cache entry (as of late 2026)?
- [x] 5 minutes, refreshed on every hit
- [ ] 24 hours from the first write
- [ ] 60 seconds, never refreshed
- [ ] Until the API key is rotated
Why: A 1-hour lifetime is available at a higher write price.

### mcq cache-break-even
Q: A cache write costs 1.25× and a read 0.1× of base input. When does caching a prefix pay off?
- [x] From the first reuse
- [ ] After about ten reuses
- [ ] Only for prompts above 100k tokens
- [ ] Only together with the batch API
Why: Two requests cost 1.25 + 0.1 = 1.35 units instead of 2.

### recall batch-tradeoff
Q: What is the typical batch API trade-off (as of late 2026)?
A: About 50% cheaper, results within up to 24 hours
Why: Use it for evals, backfills and other work nobody is waiting for.

### recall output-latency
Q: Why does output length dominate response latency?
A: Output tokens are generated one at a time
Why: Latency ≈ time to first token + output tokens ÷ generation speed.

### explain why-cache
Q: Explain, as to a colleague, how to make a model call cheaper and faster without changing the model.
A: Output tokens cost more and are generated one by one, so ask for short outputs; caching needs a byte-identical prefix, so put stable content first; batch APIs trade latency for a lower price; then pick the smallest model that passes your evals.
