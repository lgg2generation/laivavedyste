---
key: few-shot-and-xml
topic: phase-1
title: Few-shot examples and XML-tag structure
source: https://platform.claude.com/docs/en/build-with-claude/prompt-engineering/multishot-prompting
---
# Few-shot examples and XML-tag structure

Instructions describe what you want; **examples** show it. And once a prompt mixes instructions, documents, examples and user input, the model needs to see where each part starts and ends. Few-shot examples and delimiters such as XML tags solve those two problems.

## Few-shot (multishot) prompting

A few input/output pairs in the prompt are one of the most reliable ways to pin down format, tone and edge-case handling. Anthropic's guidance is to include **3–5 examples** and to make them:

- **Relevant:** close to your real inputs, not toy cases.
- **Diverse:** covering edge cases and varied enough that the model doesn't latch onto an accidental pattern.
- **Clearly marked:** wrapped in `<example>` tags (several inside `<examples>`) so the model can tell them apart from the instructions.

Diversity matters because models copy *everything* the examples have in common, not only what you intended. If all five sentiment examples are labelled "positive", the model drifts towards "positive". If every example answer is one sentence long, answers get short. If every example mentions a price, the model may invent one. Balance labels, vary length and wording, and include at least one "nothing to extract" case if that can happen in production.

Examples are input tokens on **every** request. Five examples of 300 tokens each add 1,500 tokens per call; keep them stable at the start of the prompt so prompt caching can make them cheap.

## Delimiters and XML tags

Wrapping each kind of content in its own tag — `<instructions>`, `<context>`, `<document>`, `<input>` — reduces confusion about which text is an instruction and which is material to work on. There are no magic tag names: choose descriptive ones, use them consistently, and refer to them in your instructions ("Using the contract in `<contract>` tags…"). Nest them when the content is hierarchical, for example several `<document index="n">` elements inside `<documents>`.

Anthropic recommends XML-style tags for Claude; with other models, Markdown headings or clearly fenced sections work too. What matters is an unambiguous, consistent structure.

You can also ask for output inside tags, such as `<answer>…</answer>`, and extract it in code. Structured outputs (next lesson) are stricter when you need JSON.

## A prompt builder that keeps structure intact

```python
from html import escape

EXAMPLES = [
    ("Prekė atkeliavo sugadinta, noriu grąžinti.", "return_request"),
    ("When will my order ship?", "shipping_question"),
    ("Thanks, everything works!", "no_action"),
]


def build_prompt(email: str) -> str:
    examples = "\n".join(
        f"<example>\n<email>{escape(text)}</email>\n<label>{label}</label>\n</example>"
        for text, label in EXAMPLES
    )
    return (
        "<instructions>Classify the email into one label: return_request, "
        "shipping_question, no_action. Reply with the label only.</instructions>\n"
        f"<examples>\n{examples}\n</examples>\n"
        f"<email>{escape(email)}</email>"
    )
```

Note `escape()`. If user text contains `</email>` or `<instructions>`, it could otherwise close your tag early and make the rest of its text look like part of your prompt's structure. Escaping (or stripping) angle brackets in untrusted input keeps the boundaries where you put them. It is a robustness measure, not a full defence against prompt injection: the model still reads the text, so instructions that matter are enforced in code.

## Key points

- Use 3–5 relevant, diverse examples, wrapped in `<example>` tags.
- Models copy whatever the examples share: balance labels and vary length and wording.
- Examples cost input tokens on every call; keep them stable so they can be cached.
- Tag names are not special; be descriptive and consistent, and nest for hierarchy.
- Escape untrusted text so it cannot close your tags.

<!-- cards -->

### recall example-count
Q: How many few-shot examples does Anthropic suggest for best results?
A: 3 to 5
Why: Relevant, diverse and wrapped in example tags.

### recall example-diversity
Q: Why should few-shot examples be diverse?
A: So the model doesn't copy unintended shared patterns
Why: Shared length, wording or labels in the examples leak into the outputs.

### mcq unbalanced-labels
Q: All five examples in a sentiment prompt are labelled "positive". What is the likely effect?
- [x] The model over-predicts "positive"
- [ ] The model ignores the examples entirely
- [ ] The API rejects prompts with unbalanced examples
- [ ] Accuracy improves because the examples agree
Why: Models copy what examples have in common; balance the labels.

### recall magic-tags
Q: Does the model require specific XML tag names?
A: No; use descriptive, consistent names
Why: The tags only mark boundaries; refer to them by name in your instructions.

### recall escape-tags
Q: Why escape something like "</email>" inside user-supplied text?
A: So input can't close your tag and pose as structure
Why: Robustness, not a full injection defence; enforce important rules in code.

### recall example-cost
Q: What recurring cost do few-shot examples add?
A: Input tokens on every request
Why: Keep them stable at the start of the prompt so prompt caching can discount them.

### explain why-examples
Q: Explain, as to a colleague, how to choose few-shot examples so they help rather than mislead.
A: Use a few relevant, diverse examples wrapped in tags; the model copies whatever the examples share, so balance labels and vary length and wording; examples cost input tokens on every call, so keep them stable for caching.
