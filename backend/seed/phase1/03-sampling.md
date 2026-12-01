---
key: sampling
topic: phase-1
title: Sampling: temperature, top-p, max tokens, stop sequences
source: https://docs.anthropic.com/en/api/messages
---
# Sampling: temperature, top-p, max tokens, stop sequences

At each step the model produces a probability for every token in its vocabulary. **Decoding** picks one, appends it, and repeats until something stops it. Sampling parameters shape that pick; length and stop parameters decide when it ends.

## Temperature, top-p and top-k

- **Temperature** rescales the distribution before sampling. Lower values sharpen it towards the most likely tokens; higher values flatten it so less likely tokens get picked more often. Temperature near 0 approaches greedy decoding (always the top token). Ranges differ: Anthropic's API took 0–1 with a default of 1 (removed in API version 2026-10-21, as of late 2026), OpenAI's chat API takes 0–2.
- **Top-p** (nucleus sampling) keeps only the smallest set of tokens whose probabilities add up to at least `p`, then samples from that set. With `top_p = 0.9`, the long tail of unlikely tokens is cut off.
- **Top-k** keeps only the `k` most likely tokens.

Providers advise changing temperature *or* top-p, not both. And even at temperature 0 the output is **not fully deterministic**: Anthropic says so explicitly. Floating-point arithmetic on GPUs and batching with other requests can change which token wins a near tie, and one different token changes everything after it. If you need repeatable results, cache the answer or validate it; don't rely on temperature.

## The late-2026 reality: sampling knobs are disappearing

As of late 2026, many current models no longer accept custom sampling values. On Anthropic's API, Claude 4.7 and later models return a 400 error when `temperature`, `top_p` or `top_k` is set to a non-default value, and with API version 2026-10-21 (the default in the current SDKs) sending these parameters at all returns a 400, on every model. OpenAI's reasoning models generally accept only the defaults (some accept them only with reasoning turned off). On those models you steer output with the prompt, examples, structured outputs and reasoning-effort settings instead. Keep sampling parameters out of shared request builders, or make them per-model, so that switching models doesn't break requests.

## max_tokens: a hard cap, not a target

`max_tokens` (OpenAI: `max_output_tokens` / `max_completion_tokens`, depending on the endpoint) is the maximum number of tokens the model may generate. The model often stops earlier when it has finished. You are billed for the tokens actually generated, so a generous cap costs nothing by itself, but a cap that is too small **truncates** the answer mid-sentence. For JSON, a truncated answer is almost always invalid. On reasoning models the cap also has to leave room for reasoning tokens.

## Stop sequences

`stop_sequences` (OpenAI: `stop`) are strings that end generation as soon as the model produces one of them. The matched string is typically not included in the returned text. They are useful when you ask for a delimited answer and want nothing after the closing marker.

## Always check why generation stopped

Every response reports why it ended. Read it before you trust the text:

```python
def text_or_error(response: dict) -> str:
    """Accept only complete answers from an Anthropic-style Messages response."""
    reason = response["stop_reason"]
    if reason == "max_tokens":
        raise ValueError("truncated: raise max_tokens or ask for less")
    if reason == "refusal":
        raise ValueError("model declined; log it and use a fallback")
    if reason not in ("end_turn", "stop_sequence"):
        raise ValueError(f"unexpected stop_reason {reason!r}")
    return "".join(b["text"] for b in response["content"] if b["type"] == "text")


body = {
    "model": "<model id>",
    "max_tokens": 1024,
    "stop_sequences": ["</answer>"],
    "messages": [{"role": "user", "content": "Answer inside <answer> tags: ..."}],
}
```

Anthropic's `stop_reason` values include `end_turn`, `max_tokens`, `stop_sequence`, `tool_use` and `refusal`; OpenAI's Chat Completions uses `finish_reason` with `stop`, `length`, `tool_calls` and `content_filter`. A `length` or `max_tokens` stop means the output is incomplete, even though the HTTP status was 200.

## Key points

- Lower temperature sharpens the next-token distribution; top-p samples from the smallest set covering probability `p`.
- Temperature 0 is not a determinism guarantee.
- As of late 2026, many new models reject non-default sampling values, so keep these parameters per-model.
- `max_tokens` is a cap; you pay for generated tokens, and hitting the cap truncates the output.
- Check `stop_reason` / `finish_reason` before using the text.

<!-- cards -->

### recall lower-temperature
Q: What does lowering the temperature do to the next-token distribution?
A: Sharpens it towards the most likely tokens
Why: Higher temperature flattens it, so unlikely tokens are picked more often.

### recall temperature-zero
Q: Why can temperature 0 still give different outputs for the same prompt?
A: Inference itself isn't fully deterministic
Why: GPU floating-point and batching effects can flip near ties; one different token changes the rest.

### mcq top-p-meaning
Q: What does top_p = 0.9 sample from?
- [ ] The 90 most likely tokens
- [x] The smallest set of tokens whose probabilities sum to at least 0.9
- [ ] Only tokens whose probability is above 0.9
- [ ] The top 90 % of the vocabulary by rank
Why: Nucleus sampling cuts off the unlikely tail; top-k is the "k most likely" variant.

### recall truncated-json
Q: A JSON answer stopped because it hit max_tokens. What is the risk?
A: It is cut off and most likely invalid JSON
Why: Check the stop reason and raise the cap or ask for less output.

### recall sampling-400
Q: Why might a request with temperature 0.2 fail with a 400 on a recent model?
A: Many new models accept only default sampling values
Why: True of Anthropic's newer models and OpenAI's reasoning models as of late 2026; Anthropic's 2026-10-21 API version rejects the parameters entirely.

### recall max-tokens-billing
Q: Do you pay for unused max_tokens headroom?
A: No, only for tokens actually generated
Why: The cap is a limit, not a reservation; too small a cap truncates the answer.

### explain why-sampling
Q: Explain, as to a colleague, how temperature and max_tokens change what you get back from a model.
A: Lower temperature sharpens the next-token distribution, but 0 does not guarantee determinism; max_tokens is a cap, not a target, and hitting it truncates the output; always check the stop reason before using the text.
