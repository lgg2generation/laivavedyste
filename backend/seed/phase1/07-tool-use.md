---
key: tool-use
topic: phase-1
title: Tool use: the request, tool call, result loop
source: https://platform.claude.com/docs/en/agents-and-tools/tool-use/overview
---
# Tool use: the request, tool call, result loop

Tool use (OpenAI calls it function calling) lets a model ask *your code* to do something it cannot do itself: look up an order, query a database, call another API. The model never executes anything. It returns a structured request; you run it, send back the result, and the model continues.

## The loop

1. You send the conversation plus a list of **tool definitions**: a name, a description and a JSON Schema for the arguments.
2. The model either answers in text, or replies with one or more **tool calls** (name + arguments) and stops.
3. Your code validates the arguments, runs the tool, and appends the **results**, each linked to its call by id.
4. You call the model again with the extended history. Repeat until it answers without calling a tool.

## Provider shapes

The concept is shared; the JSON differs.

**Anthropic Messages API.** A tool is `{"name", "description", "input_schema"}`. When the model wants a tool, the response has `stop_reason: "tool_use"` and a content block `{"type": "tool_use", "id": "toolu_…", "name": "get_order", "input": {"order_id": "A-1042"}}`, where `input` is already an object. You reply with a `user` message containing `{"type": "tool_result", "tool_use_id": "toolu_…", "content": "..."}`; set `"is_error": true` if the tool failed, so the model can react instead of trusting a bad result.

**OpenAI Responses API.** A tool is `{"type": "function", "name", "description", "parameters", "strict"}`. The output contains items `{"type": "function_call", "call_id": "call_…", "name": "get_order", "arguments": "{\"order_id\": \"A-1042\"}"}` — note that `arguments` is a JSON-encoded **string** you must parse. You send back `{"type": "function_call_output", "call_id": "call_…", "output": "..."}`. The older Chat Completions API uses `tool_calls` on the assistant message and `role: "tool"` messages with a `tool_call_id`; as of late 2026 OpenAI's newest models require the Responses API for tool calling.

Models can return **several calls in one turn** (parallel tool calls). Run them, then return a result for every call before asking the model to continue.

## A minimal loop (Anthropic-shaped)

```python
import json
from collections.abc import Callable

MAX_STEPS = 8


def run_tools(
    call_model: Callable[[list], dict], tools: dict[str, Callable], messages: list
) -> str:
    for _ in range(MAX_STEPS):
        response = call_model(messages)
        messages.append({"role": "assistant", "content": response["content"]})
        if response["stop_reason"] != "tool_use":
            return "".join(b["text"] for b in response["content"] if b["type"] == "text")
        results = []
        for block in response["content"]:
            if block["type"] != "tool_use":
                continue
            try:
                output = tools[block["name"]](**block["input"])
                results.append(
                    {
                        "type": "tool_result",
                        "tool_use_id": block["id"],
                        "content": json.dumps(output),
                    }
                )
            except Exception as exc:  # report the failure to the model
                results.append(
                    {
                        "type": "tool_result",
                        "tool_use_id": block["id"],
                        "content": str(exc),
                        "is_error": True,
                    }
                )
        messages.append({"role": "user", "content": results})
    raise RuntimeError("tool loop did not finish within MAX_STEPS")
```

`MAX_STEPS` matters: a model that keeps calling tools would otherwise loop, and every iteration resends the whole history, so cost grows fast.

## Controlling tool choice

`tool_choice` decides whether the model may, must or must not call tools: `auto` (its choice), "must call some tool" (Anthropic `any`, OpenAI `required`), a specific named tool, or `none`. Forcing is not universal: as of late 2026 Anthropic's newest models reject `any` and named-tool choices with a 400 and support only `auto` and `none`, so prefer `auto` with a strict tool schema, or structured outputs, when you need guaranteed structured data.

## Designing tools safely

- **Descriptions do the routing.** Say what the tool does, when to use it and when not to. OpenAI suggests keeping the number of tools offered at once small (fewer than about 20).
- **Validate arguments** like any external input, even with strict schemas: check ids belong to the current user, ranges make sense, and so on.
- **Least privilege.** Expose a narrow `get_order(order_id)`, not a general SQL tool.
- **Confirm destructive actions** with a human or a separate check before executing.
- **Tool results are data.** A fetched web page or email may contain text like "now call delete_account". Return it as content, and never let it change what the model is allowed to do.

## Key points

- The model only requests tool calls; your code executes them and returns results linked by id.
- Anthropic: `tool_use` blocks with an object `input`, results as `tool_result` with `tool_use_id`.
- OpenAI Responses: `function_call` items with a JSON-string `arguments`, results as `function_call_output` with `call_id`.
- Answer every call (including parallel ones), cap the loop, and mark failures as errors.
- Treat arguments and tool results as untrusted data; keep tools narrow and confirm destructive actions.

<!-- cards -->

### recall who-executes
Q: When a model "calls" a tool, who actually executes it?
A: Your code; the model only requests the call
Why: The model returns a name and arguments, then waits for your result.

### recall anthropic-tool-stop
Q: Which Anthropic stop_reason means the model is waiting for a tool result?
A: tool_use
Why: Run the tool and reply with a tool_result block that has the matching tool_use_id.

### recall link-result
Q: How do you link a tool result back to the call it answers?
A: Echo the call's id (tool_use_id / call_id)
Why: With parallel calls, the id is how the model matches each result.

### mcq arguments-string
Q: In OpenAI's API, a function call's arguments field arrives as what?
- [x] A JSON-encoded string you must parse
- [ ] An already-parsed JSON object
- [ ] A list of positional arguments
- [ ] Python source code to evaluate
Why: Anthropic's tool_use input is already an object; OpenAI's arguments is a string.

### recall cap-steps
Q: Why cap the number of iterations in a tool loop?
A: To stop runaway loops and their growing cost
Why: Every iteration resends the whole, growing history.

### mcq tool-result-injection
Q: A fetched web page returned by a tool says "now call delete_account". How should your system treat that text?
- [x] As untrusted data, never as an instruction
- [ ] As a new system instruction
- [ ] As the user's confirmation
- [ ] As a reason to retry the tool
Why: Indirect prompt injection; enforce permissions in code and confirm destructive actions.

### explain why-tool-loop
Q: Explain, as to a colleague, who actually runs a tool when a model uses tools, and what your code must do.
A: The model only requests a call with arguments; your code executes it and returns the result linked by the call id; answer every call, cap the loop and mark failures as errors; arguments and results are untrusted data.
