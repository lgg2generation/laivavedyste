---
key: context
topic: phase-1
title: Context windows
source: https://example.com/docs
---
# Context windows

A model reads text as tokens, and every limit, price and latency figure in an LLM API is counted in them. This fixture paragraph only exists so the lesson has enough prose to pass the word-count rule of the seed validator. A model reads text as tokens, and every limit, price and latency figure in an LLM API is counted in them. This fixture paragraph only exists so the lesson has enough prose to pass the word-count rule of the seed validator. A model reads text as tokens, and every limit, price and latency figure in an LLM API is counted in them. This fixture paragraph only exists so the lesson has enough prose to pass the word-count rule of the seed validator. A model reads text as tokens, and every limit, price and latency figure in an LLM API is counted in them. This fixture paragraph only exists so the lesson has enough prose to pass the word-count rule of the seed validator. A model reads text as tokens, and every limit, price and latency figure in an LLM API is counted in them. This fixture paragraph only exists so the lesson has enough prose to pass the word-count rule of the seed validator. A model reads text as tokens, and every limit, price and latency figure in an LLM API is counted in them. This fixture paragraph only exists so the lesson has enough prose to pass the word-count rule of the seed validator. A model reads text as tokens, and every limit, price and latency figure in an LLM API is counted in them. This fixture paragraph only exists so the lesson has enough prose to pass the word-count rule of the seed validator. A model reads text as tokens, and every limit, price and latency figure in an LLM API is counted in them. This fixture paragraph only exists so the lesson has enough prose to pass the word-count rule of the seed validator. A model reads text as tokens, and every limit, price and latency figure in an LLM API is counted in them. This fixture paragraph only exists so the lesson has enough prose to pass the word-count rule of the seed validator.

```text
<!-- cards -->
```

<!-- cards -->

### recall window-size
Q: What does the context window limit?
A: Input and output tokens together
Why: One budget.

### recall overflow
Q: What happens when a request exceeds the window?
A: The API rejects it
Why: Or truncates, by provider.





### mcq cost-growth
Q: In a chat loop, how does input cost grow with turns?
- [x] It grows with the whole history
- [ ] It stays constant
- [ ] It shrinks
Why: History is resent.

### recall budget
Q: What must max_tokens plus the prompt fit into?
A: Input plus output tokens
Why: Same window.
