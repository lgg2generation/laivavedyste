---
key: tokens
topic: phase-1
title: Tokens and tokenization
source: https://help.openai.com/en/articles/4936856-what-are-tokens-and-how-to-count-them
---
# Tokens and tokenization

Every number that matters in an LLM API — the context limit, the price, the rate limit, most of the latency — is counted in **tokens**, not characters or words. Before a model sees your prompt, a tokenizer splits the text into pieces from a fixed vocabulary, and each piece becomes an integer ID. The model reads IDs and predicts the next ID, one at a time.

## What a token is

Modern tokenizers are trained on large corpora with algorithms such as byte-pair encoding (BPE): frequent character sequences get their own vocabulary entry, rare ones are built from smaller pieces. Common English words are usually one token, often including the leading space (`" the"`). Rare words, long numbers, code identifiers and words in less common languages are split into several tokens.

OpenAI's rules of thumb for **English** text:

- 1 token ≈ 4 characters
- 1 token ≈ ¾ of a word, so 100 tokens ≈ 75 words
- OpenAI's own example: "You miss 100% of the shots you don't take" is 11 tokens

These are estimates for English. Each provider and model family has its own tokenizer, so the same text can produce a different token count on another model. A lower price per token is therefore not automatically a lower price per job: what you pay depends on how many tokens your text becomes on that model.

## Why non-English text costs more

Tokenizer vocabularies are dominated by the languages most common in their training data. A Lithuanian sentence such as "Sveiki, kaip sekasi šiandien?" tends to split into more, shorter pieces than its English translation, because Lithuanian word forms and letters like "š" or "ė" are less likely to have their own vocabulary entries. In practice this means more tokens for the same meaning: higher cost, an earlier hit on the context limit, and slower generation, since output is produced token by token. Always measure with the target model's tokenizer instead of assuming the English ratio.

## Tokens explain some odd model behaviour

Because the model sees token IDs rather than letters, character-level tasks are hard for it: counting the letters in a word, reversing a string or checking a spelling pattern. The word arrives as one or two opaque IDs, not as a sequence of characters. If your feature depends on exact characters (lengths, checksums, character positions), do that part in code.

## Counting tokens in practice

You need counts before a request (to stay under limits and estimate cost) and after it (to log what you actually paid for).

```python
import json

import httpx


def rough_tokens(text: str) -> int:
    """English-only estimate; real tokenizers differ by model and language."""
    return max(1, len(text) // 4)


def exact_input_tokens(client: httpx.Client, body: dict) -> int:
    # Anthropic exposes a counting endpoint that takes the same body as a message;
    # the client is assumed to carry the base URL and auth headers.
    response = client.post("/v1/messages/count_tokens", content=json.dumps(body))
    response.raise_for_status()
    return response.json()["input_tokens"]
```

OpenAI publishes its tokenizers as the open-source `tiktoken` library, so you can count locally; Anthropic offers a token-counting endpoint. Either way, the `usage` object in each API response is what you are billed on, so log it with every call.

Two more things count as tokens even when you don't see them. Tool definitions and system prompts are input tokens on every request. Models that "think" before answering produce **reasoning tokens**; they are billed as output tokens even when the provider hides or summarizes them, so a short visible answer can still be an expensive one.

## Key points

- Limits, prices and latency are measured in tokens; English averages about 4 characters or ¾ of a word per token.
- Tokenizers differ between providers, so compare cost per job, not price per token.
- Lithuanian and other less common languages use more tokens for the same meaning.
- Models see token IDs, not letters, which is why character-level tasks are unreliable.
- Bill from the response's `usage`; hidden reasoning tokens are billed as output.

<!-- cards -->

### recall chars-per-token
Q: Rule of thumb for English text: about how many characters make one token?
A: About 4 characters
Why: OpenAI's estimate for English; other languages and code differ.

### recall words-to-tokens
Q: About how many tokens is a 750-word English text?
A: About 1,000 tokens
Why: 1 token ≈ ¾ of a word, so 100 tokens ≈ 75 words.

### mcq lithuanian-cost
Q: Why does a Lithuanian paragraph usually cost more tokens than its English translation?
- [x] The tokenizer splits less common languages into more, shorter pieces
- [ ] Providers add a surcharge for non-English input
- [ ] Non-English text is translated to English before the model reads it
- [ ] Letters with diacritics are always billed as two tokens each
Why: Vocabularies favour the most common training languages, so endings and letters like "ė" get split.

### recall letter-counting
Q: Why are LLMs unreliable at counting the letters in a word?
A: They see token IDs, not individual characters
Why: A word may arrive as one or two opaque tokens. Do character-level work in code.

### mcq price-per-token
Q: Model A has a lower price per token than model B. Why might A still cost more for the same job?
- [x] A's tokenizer may turn the same text into more tokens
- [ ] Per-token prices never include the system prompt
- [ ] Providers bill whole words, not tokens
- [ ] Cheaper models cannot return a usage object
Why: Token counts are model-specific; compare cost per job.

### recall reasoning-billing
Q: Hidden reasoning ("thinking") tokens are billed as input or output?
A: As output tokens
Why: They are generated by the model even if you don't see them in full.

### explain why-tokens
Q: Explain, as to a colleague, why the same text can cost a different amount with different models and in different languages.
A: Limits and prices are counted in tokens, not words; each provider's tokenizer splits text differently, so compare cost per job; less common languages such as Lithuanian split into more tokens for the same meaning; hidden reasoning tokens are billed as output.
