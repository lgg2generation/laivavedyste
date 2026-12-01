## ADDED Requirements

### Requirement: NFR-01 All LLM calls go through one provider interface in `backend/llm`
Every model call in the backend SHALL go through the `learn_backend.llm` provider interface, `complete_json(system, data_blocks, schema, model_role, max_tokens) -> LlmResult`, so a local provider can replace Claude without changing callers. Provider hosts, provider SDK imports, the `ANTHROPIC_API_KEY` variable and the `x-api-key` header MUST NOT appear in `backend/src` outside `learn_backend/llm/`, and Claude model ids MUST NOT appear anywhere in `backend/src`: model names SHALL come only from `LLM_MODEL_SCORE` and `LLM_MODEL_DRAFT`. The Claude provider SHALL call the Anthropic Messages API with a forced tool call whose input schema is the call's schema, SHALL validate the tool input against that schema before returning it, SHALL retry 429, 500, 502, 503, 504, 529 and connection errors at most 3 times with waits of 2, 4 and 8 seconds (±20 %) or the `retry-after` value capped at 60 seconds, and MUST NOT retry other 4xx responses. Every call SHALL be recorded as an `llm_calls` row with purpose, provider, model, input and output tokens, outcome and duration; every attempt of a call that ended in a connection error or timeout (retries included, whatever the call's final outcome) SHALL add a conservative estimate to the row (its `max_tokens` as output, about one input token per 3 characters of system prompt and data) so it counts against the token budgets; the API key MUST NOT appear in any log line, error message or row. The worker MUST refuse to start without `ANTHROPIC_API_KEY` (when `LLM_PROVIDER` is `claude`, the default) or either model variable; only the `worker` compose service SHALL receive `ANTHROPIC_API_KEY`.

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
- **WHEN** `load_worker_settings` is called with `ANTHROPIC_API_KEY` absent or empty, with `LLM_MODEL_SCORE` absent, with `LLM_MODEL_DRAFT` absent, or with `LLM_PROVIDER` set to `openai`; and `create_app` (the API) is called with none of the `LLM_*` and `ANTHROPIC_*` variables set
- **THEN** each `load_worker_settings` call raises `ConfigError` whose message names the variable and contains no value, and `create_app` succeeds

#### Scenario: Provider details stay inside `llm/`
- **WHEN** `scripts/check_llm_boundary.py` runs on temp trees where `backend/src/learn_backend/pipeline/x.py` contains `api.anthropic.com`, `import anthropic`, `os.environ["ANTHROPIC_API_KEY"]` or `ollama`, and where `backend/src/learn_backend/llm/claude.py` contains the model id `claude-` + `haiku-4-5`
- **THEN** each run exits 1 and prints the file path and line number; a tree where those host and key strings appear only under `backend/src/learn_backend/llm/` exits 0; and the run over the repository at the head of this change in the `Backend tests` job exits 0

#### Scenario: Only the worker holds the provider key
- **WHEN** `check_compose_binding.py` checks `docker compose config --format json` of `backend/docker-compose.yml` in the `Backend tests` job, and a JSON fixture where the `api` service's environment contains `ANTHROPIC_API_KEY`
- **THEN** the real config passes (exit 0) with `ANTHROPIC_API_KEY` present only in `worker`'s environment, and the fixture fails (exit 1) naming `api` and `ANTHROPIC_API_KEY`

## MODIFIED Requirements

### Requirement: SEC-02 Secrets only in env
Backend secrets (database password, API token hashes, the LLM provider key `ANTHROPIC_API_KEY`) SHALL come only from environment variables. `backend/.env.example` SHALL list every variable with placeholder values, and `.env` files MUST be ignored by git. Secret values MUST NOT appear in code, compose files or the Docker image; tests MAY contain only a fixed CI-only token and fake provider keys that do not have a real key's shape.

#### Scenario: .env is ignored
- **WHEN** `git check-ignore backend/.env` and `git check-ignore .env` are run in the repository
- **THEN** both exit 0, and `git check-ignore backend/.env.example` exits 1

#### Scenario: Example lists every variable
- **WHEN** the variable names in `backend/.env.example` are compared with every `${VAR}` referenced in `backend/docker-compose.yml`
- **THEN** every referenced variable appears in `.env.example`

#### Scenario: Compose takes secrets from env
- **WHEN** `backend/docker-compose.yml` is read
- **THEN** `POSTGRES_PASSWORD`, `API_TOKENS` and `ANTHROPIC_API_KEY` appear only as `${…}` references, never as literal values

#### Scenario: Image carries no env file
- **WHEN** the `Backend tests` CI job builds the image after writing a `backend/.env` containing `SECRET_MARKER=1`
- **THEN** `docker run --rm learn-backend sh -c '! grep -rqs SECRET_MARKER /app && ! find / -xdev -name .env 2>/dev/null | grep -q .'` exits 0 because `.dockerignore` excludes `.env`, and the job deletes `backend/.env` afterwards
