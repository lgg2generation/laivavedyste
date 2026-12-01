---
key: model-evals
topic: phase-1
title: Comparing models with a small eval set
source: https://platform.claude.com/docs/en/test-and-evaluate/develop-tests
---
# Comparing models with a small eval set

"This model feels better" is not evidence. Prompt tweaks, model upgrades and provider switches change behaviour in ways you won't notice by trying three inputs by hand. An **eval set** is the LLM version of a test suite: fixed inputs, known good answers, and a score you can compare between runs.

## Build the set

Start with success criteria that are specific and measurable ("extracts the invoice total to the cent", "answers in Lithuanian", "p95 latency under 3 s"), then write cases that test them:

- **Task-specific:** mirror the real distribution of inputs, not idealized ones.
- **Include edge cases:** missing fields, unusual formats, very long and very short inputs, inputs in the "wrong" language, inputs that are not what the feature expects at all.
- **Golden answers:** for each input, the expected output (or the properties it must have).
- **Automate grading** wherever you can, so the eval is cheap to run on every change. Anthropic's guidance even prefers more cases with automated grading over fewer hand-graded ones.

Twenty to fifty cases is enough to start catching regressions; grow the set every time you find a real failure.

Keep eval cases out of the prompt. If an eval item is also a few-shot example, the model has seen the answer and the score is inflated.

## Grade it

From most to least preferred:

1. **Code-based grading:** exact match, normalized match (trim, case, dates to ISO, amounts to cents), JSON-schema validity, "contains the order id". Fast, cheap and reliable.
2. **LLM-as-judge:** another model grades against a clear rubric, for things code can't check (tone, faithfulness of a summary). Give it a specific rubric and ask for a fixed label. Before trusting it, check its grades against human labels on a sample.
3. **Human grading:** the most flexible and the slowest; use it to calibrate the other two, not on every run.

## Compare models fairly

Run every model on the **same** items with the same grading, and record per item:

- correctness (overall and per field for extraction),
- schema-valid rate,
- latency (p50 and p95, not only the average),
- tokens and cost, from the `usage` object.

Report **cost per successful item** as well as cost per request: a cheaper model with a lower success rate can cost more per useful answer.

Give each model a fair prompt. A prompt tuned for one model may underperform on another; it's legitimate to adjust the prompt per model, as long as you record which prompt produced which score.

## Mind the noise

Small sets have coarse resolution. With 20 items, each item is worth **5 percentage points**: 17/20 versus 16/20 is one item, well within noise. Outputs also vary between runs, so run each item several times (three is a good start) and look at the spread. Treat a difference as real when it holds across repeats and is larger than a couple of items, and look at *which* items fail — a model that fails on every Lithuanian date is a different problem from random misses.

## A minimal harness

```python
import statistics
from dataclasses import dataclass


@dataclass
class Result:
    item_id: str
    correct: bool
    latency_s: float
    cost: float


def summarize(results: list[Result]) -> dict[str, float]:
    latencies = sorted(r.latency_s for r in results)
    successes = sum(r.correct for r in results)
    total_cost = sum(r.cost for r in results)
    return {
        "accuracy": successes / len(results),
        "p50_s": statistics.median(latencies),
        "p95_s": latencies[min(len(latencies) - 1, int(0.95 * len(latencies)))],
        "cost_per_success": total_cost / successes if successes else float("inf"),
    }
```

## Key points

- An eval set is fixed inputs plus golden answers plus automated grading; start with 20–50 task-specific cases including edge cases.
- Prefer code-based grading; validate an LLM judge against human labels before relying on it.
- Compare models on identical items: accuracy, schema-valid rate, p50/p95 latency, cost per successful item.
- With 20 items one item is 5 points; repeat runs and don't trust one-item differences.
- Never reuse eval items as prompt examples.

<!-- cards -->

### recall code-grading
Q: Which grading method should you prefer when correctness can be checked in code?
A: Code-based grading (exact or normalized match)
Why: Fast, cheap and reliable; LLM judges and humans are for what code can't check.

### recall item-weight
Q: In a 20-item eval set, how much accuracy is one item worth?
A: 5 percentage points
Why: So 17/20 vs 16/20 is a one-item difference, within noise.

### mcq close-scores
Q: In a single run, model A scores 17/20 and model B 16/20. What should you conclude?
- [x] Too close to call; repeat runs or add items
- [ ] A is clearly the better model
- [ ] B is better, because it lost only one item
- [ ] Neither is usable, since neither scored 20/20
Why: One item out of 20 is within run-to-run noise.

### recall judge-calibration
Q: What should you do before relying on an LLM-as-judge?
A: Check its grades against human labels on a sample
Why: A judge with an unclear rubric can be confidently wrong.

### recall eval-leakage
Q: Why must eval items never double as few-shot examples in the prompt?
A: The model has seen the answers, so scores inflate
Why: Keep the eval set separate from anything the model is shown.

### recall cost-per-success
Q: Which cost metric is better than cost per request when comparing models?
A: Cost per successful item
Why: A cheap model that fails often can cost more per useful answer.

### explain why-eval-set
Q: Explain, as to a colleague, how to compare two models fairly for your task.
A: Build a fixed set of task-specific inputs with golden answers and automated grading; run both models on identical items; compare accuracy, valid-output rate, latency and cost per successful item; with few items, repeat runs and ignore one-item differences.
