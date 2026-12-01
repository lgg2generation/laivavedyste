---
key: errors-and-retries
topic: phase-1
title: Errors, rate limits, retries and backoff
source: https://platform.claude.com/docs/en/api/errors
---
# Errors, rate limits, retries and backoff

LLM APIs fail more often than a typical internal service: shared capacity runs out, requests are large and slow, and per-minute limits are tight. A client that retries the right errors, in the right way, makes the difference between "the AI feature is flaky" and "it just works".

## Sort errors before you retry

| Status | Meaning | Retry? |
|---|---|---|
| 400 | Invalid request (bad parameter, input too long, unsupported feature) | No — fix the request |
| 401 / 403 | Bad key / no permission | No |
| 404, 413 | Wrong path or model id / request too large | No |
| 408, 409 | Request timeout / conflict | Yes, with backoff |
| 429 | Rate limit (or quota/spend cap) | Usually, after waiting |
| 500, 503, 504 | Provider error or timeout | Yes, with backoff |
| 529 | Anthropic: API overloaded | Yes, with backoff |

Connection errors and client-side timeouts are retryable too, and so are 408 (request timeout) and 409 (conflict), which the official SDKs also retry. Retrying a 400 just repeats the same failure and costs time.

**Not every 429 is temporary.** A rate-limit 429 clears in seconds. A 429 because you exhausted a monthly spend cap or prepaid quota will fail until someone changes billing: Anthropic marks a usage-tier spend-cap 429 with an error code (`error.details.error_code`) and sends no `retry-after` header (a spend limit you set yourself returns a 400 instead, as of late 2026), and OpenAI returns an `insufficient_quota` error. Detect these by the error code in the body, not by the message text, and stop retrying.

## How rate limits work

Providers limit **requests per minute** and **tokens per minute**, often separately for input and output tokens, per model and per organization tier. Anthropic describes its limiter as a token bucket that refills continuously, so a burst inside a few seconds can trigger a 429 even when your per-minute total is under the limit. Responses carry headers with the remaining budget (for example `anthropic-ratelimit-requests-remaining`), and 429s usually include `retry-after`: wait at least that long.

Two useful consequences: spread bulk jobs evenly instead of firing them all at once, and remember that cached input is cheaper on limits too (on Anthropic, cache reads don't count towards the input-tokens-per-minute limit).

## Exponential backoff with jitter

When no `retry-after` is given, wait longer after each failure, and add randomness so that many clients don't retry in lockstep. The widely used "full jitter" variant: `delay = random(0, min(cap, base * 2**attempt))`. With `base = 0.5 s` and `cap = 8 s`, the upper bounds are 0.5, 1, 2, 4, 8 s.

```python
import random
import time

import httpx

RETRYABLE = {408, 409, 429, 500, 502, 503, 504, 529}


def post_with_retries(client: httpx.Client, url: str, body: dict, attempts: int = 4) -> dict:
    for attempt in range(attempts):
        try:
            response = client.post(url, json=body, timeout=60.0)
        except httpx.TransportError:
            response = None
        if response is not None and response.status_code < 400:
            return response.json()
        if response is not None and response.status_code not in RETRYABLE:
            response.raise_for_status()  # 400, 401, 403, 404, 413: fix, don't retry
        if attempt == attempts - 1:
            break
        retry_after = response.headers.get("retry-after") if response is not None else None
        delay = float(retry_after) if retry_after else random.uniform(0, min(8.0, 0.5 * 2**attempt))
        time.sleep(delay)
    raise RuntimeError("model call failed after retries")
```

A real client also checks the error body for quota or spend-cap codes before retrying a 429.

## SDK retries, timeouts and side effects

The official Python SDKs from Anthropic and OpenAI already retry (twice by default, as of late 2026) with backoff, honouring `retry-after`. Use either the SDK's retries **or** your own loop, not both: three attempts around three attempts is nine requests, nine times the latency and possibly nine bills for long prompts.

Set explicit **timeouts**. Long, non-streaming generations can take minutes, so pick a timeout per use case, and stream long outputs.

Retries repeat **work**, and sometimes effects. A request that timed out on your side may have completed on the provider's side and been billed. In a tool loop, re-running a step can repeat a tool call such as "send email", so make tools idempotent (for example, with an idempotency key) before you retry around them.

Finally, log the provider's request id (Anthropic: `request-id` header) with every failure; it is what support asks for.

## Key points

- Retry 408, 409, 429, 5xx, 529 and network errors with backoff; never retry 400/401/403/404/413.
- Quota or spend-cap 429s are not temporary; detect them by error code and stop.
- Limits are per minute for requests and tokens; bursts can trip a continuously refilling bucket.
- Full jitter: `random(0, min(cap, base·2^n))`, but honour `retry-after` when present.
- Use one retry layer (SDK or yours), set timeouts, make side effects idempotent, and log request ids.

<!-- cards -->

### recall retry-400
Q: Should you retry a 400 invalid_request_error?
A: No; fix the request
Why: The same request fails the same way; retry only 408, 409, 429, 5xx, 529 and network errors.

### recall retry-after
Q: After a 429, which response header tells you how long to wait?
A: retry-after
Why: Honour it before falling back to your own backoff schedule.

### mcq non-retryable-429
Q: Which 429 should your client NOT keep retrying automatically?
- [x] One caused by an exhausted spend cap or quota
- [ ] One caused by too many requests per minute
- [ ] One caused by too many output tokens per minute
- [ ] One caused by a short burst of parallel requests
Why: Quota and spend-cap 429s last until billing changes; check the error code in the body.

### recall jitter-why
Q: Why add random jitter to backoff delays?
A: So clients don't all retry in synchronized waves
Why: Fixed delays make many clients hit the API again at the same moment.

### recall full-jitter
Q: Full-jitter backoff delay for attempt n, with base b and cap c?
A: random(0, min(c, b·2^n))
Why: Exponential growth bounded by a cap, with the whole range randomized.

### recall double-retries
Q: What goes wrong if you wrap your own retry loop around an SDK that also retries?
A: Attempts multiply, along with latency and cost
Why: Three attempts around three attempts is nine requests; use one retry layer.

### explain why-retry-some
Q: Explain, as to a colleague, which API errors you should retry and how.
A: Retry rate limits, overload, server and network errors with exponential backoff and jitter, honouring retry-after; never retry bad requests or auth errors; spend-cap 429s are not temporary; use one retry layer, timeouts and idempotent side effects.
