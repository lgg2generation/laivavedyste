## MODIFIED Requirements

### Requirement: NFR-01 All LLM calls go through one provider interface in `backend/llm`
Every model call in the backend SHALL go through the `learn_backend.llm` provider interface, `complete_json(system, data_blocks, schema, model_role, max_tokens) -> LlmResult`, so a local provider can replace Claude without changing callers. Provider hosts, provider SDK imports, the `ANTHROPIC_API_KEY` variable and the `x-api-key` header MUST NOT appear in `backend/src` outside `learn_backend/llm/`, and Claude model ids MUST NOT appear anywhere in `backend/src`: model names SHALL come only from `LLM_MODEL_SCORE`, `LLM_MODEL_DRAFT` and `LLM_MODEL_GRADE`, one per model role (`score`, `draft`, `grade`). Code under `backend/src/learn_backend/api/` and `main.py` MUST NOT import `learn_backend.pipeline.process`, `learn_backend.worker` or `learn_backend.grading.run`, so the API process never loads code that calls a model; `scripts/check_llm_boundary.py` SHALL fail on such an import. The Claude provider SHALL call the Anthropic Messages API with a forced tool call whose input schema is the call's schema, SHALL validate the tool input against that schema before returning it, SHALL retry 429, 500, 502, 503, 504, 529 and connection errors at most 3 times with waits of 2, 4 and 8 seconds (±20 %) or the `retry-after` value capped at 60 seconds, and MUST NOT retry other 4xx responses. Every call SHALL be recorded as an `llm_calls` row with purpose, provider, model, input and output tokens, outcome and duration; every attempt of a call that ended in a connection error or timeout (retries included, whatever the call's final outcome) SHALL add a conservative estimate to the row (its `max_tokens` as output, about one input token per 3 characters of system prompt and data) so it counts against the token budgets; the API key MUST NOT appear in any log line, error message or row. The worker MUST refuse to start without `ANTHROPIC_API_KEY` (when `LLM_PROVIDER` is `claude`, the default), `LLM_MODEL_SCORE` or `LLM_MODEL_DRAFT`, and the grader (FR-24) without `ANTHROPIC_API_KEY` or `LLM_MODEL_GRADE`; each process requires only the model variables of the roles it uses. Only the `worker` and `grader` compose services SHALL receive `ANTHROPIC_API_KEY`; neither publishes a port, and the `api` service MUST NOT receive it.

#### Scenario: The request the Claude provider sends
- **WHEN** a `ClaudeProvider` built with key `test-key` and `LLM_MODEL_DRAFT=model-under-test` calls `complete_json` with role `draft`, system `S`, one data block `article_text` = `hello`, a schema `X` and `max_tokens` 3000, against an `httpx.MockTransport` returning a `tool_use` block named `emit` whose `input` matches `X` and usage 120/80
- **THEN** exactly one `POST https://api.anthropic.com/v1/messages` was sent with headers `x-api-key: test-key` and `anthropic-version: 2023-06-01`, a JSON body with `model` `model-under-test`, `max_tokens` 3000, `system` `S`, one user message whose text contains `hello` inside a `<<<DATA name="article_text"` block, `tools[0].input_schema` equal to `X` and `tool_choice` `{"type": "tool", "name": "emit"}`; and the result's `data` equals the tool input with usage 120 input and 80 output tokens

#### Scenario: Retries on overload, then success
- **WHEN** the mock transport answers 429 with `retry-after: 3`, then 529, then 200 with a valid tool call
- **THEN** `complete_json` returns the result after 3 requests, and the `sleep` spy was called twice: first with 3, then with a value between 3.2 and 4.8

#### Scenario: Retries give up
- **WHEN** the mock transport answers 503 on every request
- **THEN** `complete_json` raises `ProviderError` with `retryable` true after exactly 4 requests, and the `sleep` spy was called 3 times

#### Scenario: Client errors are not retried
- **WHEN** the mock transport answers 400, and in a second case 401
- **THEN** the first raises `ProviderError` with `retryable` false and `status` 400 and the second raises `ProviderFatal`, each after exactly 1 request with `sleep` never called, and neither error's message contains `test-key`

#### Scenario: Output that is not the schema
- **WHEN** the mock transport returns a text block and no tool call, and in a second case a tool call whose `input` is missing a required field
- **THEN** both raise `InvalidOutput` carrying the response's token usage and a non-empty error list

#### Scenario: Every call is logged
- **WHEN** a pipeline run makes a score call that succeeds with usage 600/40, a draft call that returns invalid output with usage 900/1500 and a repair call that succeeds with usage 1000/1200
- **THEN** `llm_calls` holds three rows for the item: (`score`, `ok`, 600, 40), (`draft`, `invalid_output`, 900, 1500) and (`repair`, `ok`, 1000, 1200), each with `provider`, the configured `model` and a `duration_ms` ≥ 0, and no row's `error` and no captured log line contains the API key

#### Scenario: Worker settings need the key and model names
- **WHEN** `load_worker_settings` is called with `ANTHROPIC_API_KEY` absent or empty, with `LLM_MODEL_SCORE` absent, with `LLM_MODEL_DRAFT` absent, or with `LLM_PROVIDER` set to `openai`; `load_grader_settings` is called with `LLM_MODEL_GRADE` absent and with `ANTHROPIC_API_KEY` empty, and once with `DATABASE_URL`, the key and `LLM_MODEL_GRADE` set but neither `LLM_MODEL_SCORE` nor `LLM_MODEL_DRAFT`; and `create_app` (the API) is called with none of the `LLM_*` and `ANTHROPIC_*` variables set
- **THEN** each `load_worker_settings` call and the first two `load_grader_settings` calls raise `ConfigError` whose message names the variable and contains no value; the last `load_grader_settings` call returns settings whose grade model is the given one; and `create_app` succeeds

#### Scenario: Provider details stay inside `llm/`
- **WHEN** `scripts/check_llm_boundary.py` runs on temp trees where `backend/src/learn_backend/pipeline/x.py` contains `api.anthropic.com`, `import anthropic`, `os.environ["ANTHROPIC_API_KEY"]` or `ollama`, and where `backend/src/learn_backend/llm/claude.py` contains the model id `claude-` + `haiku-4-5`
- **THEN** each run exits 1 and prints the file path and line number; a tree where those host and key strings appear only under `backend/src/learn_backend/llm/` exits 0; and the run over the repository at the head of this change in the `Backend tests` job exits 0

#### Scenario: Only the worker and the grader hold the provider key
- **WHEN** `check_compose_binding.py` checks `docker compose config --format json` of `backend/docker-compose.yml` in the `Backend tests` job, and JSON fixtures where the `api` service's environment contains `ANTHROPIC_API_KEY`, where a `grader` service publishes port 9000, where `grader` runs another command, and where a fourth service `extra` receives `ANTHROPIC_API_KEY`
- **THEN** the real config passes (exit 0) with `ANTHROPIC_API_KEY` present only in the environments of `worker` and `grader`, and `grader` using image `learn-backend`, command `python -m learn_backend.worker grade-loop` and no port; each fixture fails (exit 1) naming `api`, `grader`, `grader` and `extra` respectively

#### Scenario: Grading calls use the grade model
- **WHEN** a `ClaudeProvider` built with key `test-key` and models `{"score": "s-model", "draft": "d-model", "grade": "g-model"}` calls `complete_json` with role `grade` against an `httpx.MockTransport` returning a valid tool call, and separately a `ClaudeProvider` built with only score and draft models calls `complete_json` with role `grade`
- **THEN** the first request body's `model` is `g-model`; the second call raises `ValueError` naming the role `grade` and the transport received no request

#### Scenario: The API never loads model-calling code
- **WHEN** `scripts/check_llm_boundary.py` runs on temp trees where `backend/src/learn_backend/api/grades.py` contains `from learn_backend.grading.run import grade_once`, `import learn_backend.grading.run` or `from learn_backend.grading import run`, and where `backend/src/learn_backend/main.py` contains `import learn_backend.worker`
- **THEN** each run exits 1 and prints the file path and line number; a tree where `api/grades.py` imports only `learn_backend.grading.prompts` exits 0
