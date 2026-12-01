---
key: structured-output
topic: phase-1
title: Structured output and JSON Schema
source: https://platform.claude.com/docs/en/build-with-claude/structured-outputs
---
# Structured output and JSON Schema

As soon as code consumes a model's answer, you need a shape you can parse. There are three levels of strictness, and knowing which one you are on tells you what can still go wrong.

## Three levels

1. **Prompt-only JSON.** "Reply with JSON like `{...}`." Usually works, but nothing stops a missing brace, a chatty preamble, an extra field or a misspelt key.
2. **JSON mode.** The API guarantees syntactically valid JSON, but not that it matches your schema. Fields can still be missing or have the wrong type.
3. **Schema-constrained output (structured outputs).** You send a JSON Schema and the provider constrains decoding: at each step only tokens that keep the output valid against a grammar compiled from your schema can be sampled. OpenAI calls this Structured Outputs (`json_schema` with `strict: true`), Anthropic uses `output_config.format` with a `json_schema`, and Gemini accepts a response schema. The same mechanism can apply to tool inputs ("strict" tools).

Prefer level 3 whenever your provider supports it for the model you use.

## A request with a schema

Define the shape once in Pydantic, send its JSON Schema, and parse the reply with the same model:

```python
from pydantic import BaseModel, ValidationError


class Contact(BaseModel):
    name: str
    email: str | None
    wants_demo: bool


schema = Contact.model_json_schema()
schema["additionalProperties"] = False

body = {
    "model": "<model id>",
    "max_tokens": 512,
    "output_config": {"format": {"type": "json_schema", "schema": schema}},
    "messages": [{"role": "user", "content": "Extract the contact: ..."}],
}


def parse(text: str) -> Contact | None:
    try:
        return Contact.model_validate_json(text)
    except ValidationError:
        return None  # log, then retry once or flag for review
```

The provider SDKs have helpers that do the schema conversion and parsing for you; the raw shape above is what goes over the wire on Anthropic's API.

## Schema rules differ from full JSON Schema

Constrained decoding supports a subset of JSON Schema, and each provider documents its limits:

- Objects generally need `additionalProperties: false`.
- OpenAI's strict mode requires **every** property to be listed in `required`; an optional field is expressed by allowing `null` in its type.
- Anthropic, as of late 2026, does not support numeric bounds such as `minimum`/`maximum`, string lengths such as `maxLength`, or recursive schemas: a raw schema using them is rejected, and its SDK helpers move such constraints into field descriptions and check them locally.
- The first request with a new schema is slower while the grammar is compiled; the compiled grammar is then cached for a while.

## Why you still validate

"Guaranteed" has exceptions. Anthropic's documentation lists them, and they apply in spirit to every provider:

- **Truncation:** if generation hits `max_tokens`, the JSON is cut off and won't match.
- **Refusals:** a safety refusal takes precedence over the schema.
- **Small mismatches:** for example, Anthropic notes that enum values can come back with different capitalization, so compare them case-insensitively.
- **Business rules** the schema can't express: a due date before the issue date, a total that doesn't equal the sum of the lines.

So the pattern is: constrain at the API, then validate with Pydantic (plus your own checks), and check the stop reason.

## Designing extraction schemas

- Keep them **flat** and small; every optional field and union makes the grammar more complex.
- Use **enums** for categories instead of free text.
- Make fields **nullable** when the source may not contain the value. Without a way to say "not found", the model is pushed to invent something plausible.
- Keep reasoning out of the JSON; if you want a justification, ask for a short `note` field.

## Key points

- Prompt-only JSON can break; JSON mode guarantees syntax; structured outputs constrain decoding to your schema.
- Providers support a subset of JSON Schema: `additionalProperties: false`, and in OpenAI's strict mode every field is required (optional = nullable).
- Truncation, refusals and small mismatches can still break the schema: validate with Pydantic and check the stop reason.
- Flat schemas, enums and nullable "not found" fields give better extractions.

<!-- cards -->

### recall json-mode
Q: What does JSON mode guarantee that it does not guarantee about your schema?
A: Valid JSON syntax, but not that it matches the schema
Why: Fields can still be missing or mistyped; structured outputs constrain to the schema.

### recall constrained-decoding
Q: How do structured outputs guarantee the response shape?
A: Sampling is limited by a grammar built from the schema
Why: Only tokens that keep the output valid against the schema can be chosen.

### mcq schema-can-fail
Q: In which case can a strict structured output still fail to match your schema?
- [x] Generation hit max_tokens and was cut off
- [ ] The schema sets additionalProperties to false
- [ ] The request also had a system prompt
- [ ] The response was streamed
Why: Truncation and refusals are the documented exceptions; validate and check the stop reason.

### recall strict-optional
Q: In OpenAI's strict mode, how do you make a field optional?
A: Keep it required and allow null in its type
Why: Strict mode requires every property to be listed in required.

### recall nullable-fields
Q: Why give an extraction schema nullable fields?
A: So the model can say "not found" instead of inventing
Why: Without a null option, a required field pushes the model to fill in something plausible.

### mcq first-schema-latency
Q: Why is the first request with a new schema slower than later ones?
- [x] The provider compiles the schema into a grammar, then caches it
- [ ] The model is fine-tuned on the schema before answering
- [ ] Prompt caching is turned off for new schemas for an hour
- [ ] The schema is checked by the provider's review team
Why: Later requests with the same schema reuse the cached grammar.

### explain why-validate-json
Q: Explain, as to a colleague, why you still validate output when the provider offers structured outputs.
A: Prompt-only JSON can break, JSON mode only guarantees syntax, structured outputs constrain decoding to the schema; truncation and refusals can still break it; validate with a schema library and check the stop reason; nullable not-found fields beat invented values.
