---
key: context-windows
topic: phase-1
title: Context windows and what they cost
source: https://platform.claude.com/docs/en/build-with-claude/context-windows
---
# Context windows and what they cost

The **context window** is everything a model can look at while producing a response, *including the response itself*. It is the model's working memory for one request, not its training data. Everything in the request counts: the system prompt, every message, tool definitions, tool results, images and documents, and the output the model generates (including any reasoning tokens).

As of late 2026, frontier models offer windows from roughly 200k to 1M tokens or more, and the maximum output per request is capped separately (often in the tens of thousands of tokens up to around 128k). Check the model page before you design around a number: windows differ by model and sometimes by platform.

## The API is stateless, so history is resent

Chat APIs keep no memory between calls. To continue a conversation, your client sends the whole history again: system prompt, every earlier user turn and every earlier assistant answer, plus the new message. The assistant's reply then becomes part of the input for the next turn.

That makes the input of each turn grow linearly, and the **total** input over a conversation grow roughly quadratically. A worked example: a 2,000-token system prompt, and each turn adds a 500-token user message and a 500-token answer.

```python
SYSTEM, USER, ANSWER = 2_000, 500, 500


def input_tokens_for_turn(n: int) -> int:
    """Input of turn n (1-based): system + all earlier turns + the new message."""
    return SYSTEM + (n - 1) * (USER + ANSWER) + USER


total = sum(input_tokens_for_turn(n) for n in range(1, 21))
print(total)  # 240000 input tokens over 20 turns
```

Only 20,000 tokens of new text were written by the user and the model, but the conversation was billed for 240,000 input tokens. Long chats, agent loops that append tool results, and big documents pasted early in a thread are where costs quietly climb.

## What happens at the limit

There is no silent truncation at the API level. If the input alone is larger than the window, the request is rejected with an error (a 400 on Anthropic's and OpenAI's APIs). Some newer models accept a request whose input plus `max_tokens` exceeds the window and simply stop when the window fills, reporting a dedicated stop reason. Either way, keeping the conversation inside the window is your application's job. Count tokens before sending, and choose a strategy:

- **Sliding window:** drop or shorten the oldest turns.
- **Summarize:** replace old turns with a short summary the model wrote earlier.
- **Retrieve:** keep documents outside the prompt and insert only the relevant chunks (see the embeddings lesson).
- **Provider-side compaction or context editing:** some APIs can summarize or clear old tool results for you; check what your provider offers.

Prompt caching (a later lesson) makes a repeated prefix cheaper, but cached tokens still occupy the window.

## Bigger is not automatically better

Recall degrades as context grows. The paper "Lost in the Middle" (Liu et al., 2023) showed that models use information at the start or end of a long context more reliably than information buried in the middle, and providers describe the general effect as quality loss with very long inputs. Two practical habits follow:

1. Curate. Send what the task needs, not everything you have. Fewer, relevant tokens beat a full window.
2. Put long documents at the **top** of the prompt and the question or instructions at the **end**. Anthropic reports noticeably better answers with that order for long, multi-document inputs.

## Key points

- The window holds input *and* output: system prompt, history, tools, tool results, documents, reasoning and the answer.
- APIs are stateless; each turn resends the history, so total input grows roughly quadratically with turns.
- Input over the window is rejected, not silently truncated; trimming, summarizing or retrieving is your job.
- Long contexts lose detail in the middle; put long documents first and the question last.

<!-- cards -->

### recall window-includes-output
Q: Besides your prompt, what else must fit inside the context window?
A: The model's output, including any reasoning
Why: The window covers everything the model reads and writes for one request.

### recall stateless-history
Q: Why does the input of each turn grow during a long chat?
A: The full history is resent on every request
Why: The API is stateless; the client sends system prompt and all earlier turns each time.

### mcq twenty-turn-cost
Q: A 2,000-token system prompt; every turn adds a 500-token message and a 500-token answer. Roughly how many input tokens do 20 turns bill?
- [ ] About 20,000
- [ ] About 60,000
- [x] About 240,000
- [ ] About 2,000,000
Why: Turn n sends 2,000 + 1,000·(n−1) + 500 tokens; summed over 20 turns that is 240,000.

### recall input-too-long
Q: What does the API do when the input alone is larger than the context window?
A: Rejects the request with an error
Why: There is no silent truncation at the API level; trimming is the application's job.

### recall long-doc-order
Q: In a long prompt, where should the documents go relative to the question?
A: Documents first, question at the end
Why: Anthropic reports better answers on long, multi-document inputs with this order.

### mcq lost-in-the-middle
Q: What does the "lost in the middle" finding describe?
- [x] Facts placed mid-context are used less reliably than those at the start or end
- [ ] The API drops the middle of the history to fit the window
- [ ] Tokens lost when a stream is interrupted halfway
- [ ] Cache misses for content between two cache breakpoints
Why: Liu et al. (2023); long context does not mean even attention to all of it.

### explain why-window-fills
Q: Explain, as to a colleague, why a long chat gets slower and more expensive with every turn.
A: The API is stateless, so every turn resends the whole history; the window must hold system prompt, history, tools, documents and the answer; total input grows roughly quadratically with turns; trimming, summarizing or retrieving is your job, the API rejects overflow.
