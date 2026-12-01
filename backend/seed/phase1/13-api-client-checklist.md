---
key: api-client-checklist
topic: phase-1
title: Putting it together: a Phase 1 API client checklist
source: https://genai.owasp.org/llmrisk/llm01-prompt-injection/
---
# Putting it together: a Phase 1 API client checklist

The earlier lessons each covered one piece. This one assembles them into the shape of a production FastAPI service that calls LLMs, as a checklist you can hold a real codebase against.

## 1. One gateway, one interface

All model calls go through one backend module. The phone app, the browser and other services never talk to a provider directly, and **provider keys live only on the server**, in environment variables or a secret store — never in app code, the repository or logs.

Inside that module, put providers behind a small interface so callers don't care which vendor answers:

```python
from dataclasses import dataclass
from typing import Protocol


@dataclass
class Completion:
    text: str
    stop_reason: str
    input_tokens: int
    output_tokens: int
    cached_input_tokens: int
    request_id: str | None


class LLMProvider(Protocol):
    def complete(
        self, system: str, messages: list[dict], max_tokens: int, schema: dict | None = None
    ) -> Completion: ...
```

Each adapter (Anthropic, OpenAI, a local model) translates this into its own request shape, maps the stop reason and the usage fields, and raises your own error types. Swapping or comparing providers — the Phase 1 project — becomes a configuration change.

## 2. Building the request

- Stable content first (system prompt, tool definitions, few-shot examples, reference documents) so it can be **cached**; the per-request input last.
- Untrusted input (user text, fetched pages, file contents) in the user turn, **delimited** and escaped.
- An explicit `max_tokens` per use case; sampling parameters only where the model supports them.
- A schema (structured outputs) whenever code consumes the result.
- Token count checked against the window for anything that can grow: chat history, documents, tool results.

## 3. Calling

- One retry layer (SDK or your own) with backoff and jitter; honour `retry-after`; never retry 4xx validation errors; stop on quota or spend-cap errors.
- Explicit timeouts; streaming for long outputs and for anything a user watches.
- Tool loops with a maximum number of steps.

## 4. Handling the response

- Check the stop reason **before** using the text: truncated (`max_tokens`/`length`) or refused output can look plausible.
- Validate with Pydantic and your business rules; on failure, retry once with the validation error or return a typed error — never pass unvalidated output downstream.
- Treat the model's output as untrusted too: escape it before rendering it as HTML, and never execute it as code or SQL.

## 5. Prompt injection

OWASP ranks prompt injection as the top risk for LLM applications (LLM01). **Direct** injection comes from the user's own input; **indirect** injection comes from content the model reads on the user's behalf — a web page, an email, a PDF, a tool result. Because models can't reliably separate instructions from data, OWASP's mitigations are mostly architectural:

- constrain the model's role and behaviour in the system prompt, and validate outputs against expected formats;
- give tools and credentials the **least privilege** the feature needs;
- require **human approval** for high-risk actions (sending, deleting, paying);
- clearly separate and label untrusted external content;
- test adversarially, for example with eval items that contain injected instructions.

The rule of thumb: assume any text the model reads may try to instruct it, and make sure the worst it can do is limited by your code, not by the model's good behaviour.

## 6. Observability and budgets

Log for every call: provider, model, latency, input/output/cached tokens, cost, stop reason and the provider's request id. Don't log secrets, and mask personal data before it reaches logs (or a model). Put limits in place against runaway spend: per-user and per-feature budgets, `max_tokens`, maximum tool steps. OWASP lists unbounded consumption as a risk of its own.

## 7. Evals in the loop

Keep the eval set in the repository and run it when prompts, schemas or models change, comparing accuracy, schema-valid rate, latency and cost per successful item against the last accepted run.

## Key points

- One server-side gateway holds the keys; providers sit behind one interface.
- Stable prefix first for caching; untrusted input delimited in the user turn; schemas for machine-read output.
- One retry layer, timeouts, streaming, capped tool loops.
- Check the stop reason, validate output, and treat model output as untrusted.
- Prompt injection (OWASP LLM01) is mitigated architecturally: least privilege, human approval, labelled external content, adversarial tests.
- Log tokens, cost, latency and request ids; set budgets; run evals on every change.

<!-- cards -->

### recall key-location
Q: Where may LLM provider API keys live in this architecture?
A: Only on the server, in env or a secret store
Why: Clients call your gateway; keys never ship in apps, repositories or logs.

### recall provider-interface
Q: Why put provider calls behind one small interface?
A: To swap or compare providers without touching callers
Why: Each adapter maps request shape, stop reasons and usage to your own types.

### mcq indirect-injection
Q: Indirect prompt injection reaches the model through what?
- [x] Content it reads for the user, such as a web page or tool result
- [ ] The system prompt you wrote
- [ ] The provider's model weights
- [ ] The HTTP headers of the API call
Why: Direct injection comes from the user's own input; indirect from third-party content.

### recall high-risk-actions
Q: Which control does OWASP recommend for high-risk actions such as sending or deleting?
A: Human approval before executing
Why: Together with least privilege, it limits what an injected instruction can do.

### recall log-fields
Q: Which per-call fields should you log for cost and debugging?
A: Model, input/output/cached tokens, latency, request id
Why: Plus stop reason and computed cost; never secrets or unmasked personal data.

### recall check-stop-first
Q: Why check the stop reason before using a model's output?
A: Truncated or refused output can still look plausible
Why: A 200 response is not a complete answer; max_tokens or refusal stops need handling.

### explain why-gateway
Q: Explain, as to a colleague, the main parts of a production-ready LLM API client.
A: One server-side gateway holds the keys behind one provider interface; stable prefix first, untrusted input delimited, schemas for machine-read output; one retry layer with timeouts; validate output and treat it as untrusted; log tokens, cost and latency and run evals on every change.
