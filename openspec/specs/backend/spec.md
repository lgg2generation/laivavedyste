# Backend

## Requirements

### Requirement: NFR-03 Tailscale-only binding and per-device bearer token
The backend SHALL publish its HTTP port on the host only at the address in `TAILSCALE_IP`, and Postgres MUST NOT be published on the host at all. Every request except `GET /health` MUST carry `Authorization: Bearer <token>` for a token whose SHA-256 hash is listed in `API_TOKENS`, checked before any of the request body is read; the comparison MUST be constant-time; request bodies over 1 MiB MUST be rejected with 413, and the backend MUST refuse to start when `API_TOKENS` or `DATABASE_URL` is missing or malformed.

#### Scenario: Request without a token
- **WHEN** `GET /topics` is sent with no `Authorization` header
- **THEN** the response is 401 with header `WWW-Authenticate: Bearer` and body `{"detail": "unauthorized"}`

#### Scenario: Request with a wrong token or scheme
- **WHEN** `GET /lessons` is sent with `Authorization: Bearer not-a-real-token`, or with `Authorization: Basic <the valid token>`
- **THEN** the response is 401 and the body does not contain the presented token

#### Scenario: Request with a valid device token
- **WHEN** `API_TOKENS` is `pixel8:<sha256 of T>` and `GET /topics` is sent with `Authorization: Bearer T`
- **THEN** the response is 200

#### Scenario: Every content route is protected
- **WHEN** each of `POST`/`GET /topics`, `/lessons`, `/cards` and `GET`/`PATCH`/`DELETE` on `/{collection}/{id}` is sent without a token
- **THEN** every response is 401, and no row is created, changed or deleted

#### Scenario: Health needs no token
- **WHEN** `GET /health` is sent without a token
- **THEN** the response is 200 with body `{"status": "ok"}`

#### Scenario: API docs are not served
- **WHEN** `GET /docs`, `GET /redoc` or `GET /openapi.json` is sent with a valid token, or without one
- **THEN** the response is 404 with the token and 401 without it (every path but `GET /health` needs a token, so nothing about the routes is revealed)

#### Scenario: Token is checked before the body is read
- **WHEN** `POST /topics` is sent without a token, with `Content-Type: application/json` and the malformed body `{`
- **THEN** the response is 401, not a body-parsing error

#### Scenario: Oversized request body
- **WHEN** an authenticated `POST /topics` declares a `Content-Length` over 1 MiB, or streams more than 1 MiB without a length
- **THEN** the response is 413 and no row is created

#### Scenario: Token verification returns the device
- **WHEN** `verify_token(T, parse_tokens("pixel8:<sha256 of T>,laptop:<sha256 of U>"))` and `verify_token("x", …)` are called
- **THEN** the first returns `"pixel8"` and the second returns `None`

#### Scenario: Minted token round-trips
- **WHEN** `python3 -m learn_backend.tokens new pixel8` is run
- **THEN** it prints a token of at least 43 characters and a line `pixel8:<64 hex chars>`, and `verify_token` with that token and that line returns `"pixel8"`

#### Scenario: Missing or malformed configuration
- **WHEN** `load_settings` is called with `API_TOKENS` absent, empty, or containing `pixel8:nothex`, or with `DATABASE_URL` absent or empty
- **THEN** it raises `ConfigError` whose message names the variable and does not contain its value, and `create_app()` raises the same `ConfigError` when `API_TOKENS` is missing

#### Scenario: Compose publishes the API only on the Tailscale address
- **WHEN** `docker compose config --format json` for `backend/docker-compose.yml` with `TAILSCALE_IP=100.100.100.100` is checked by `scripts/check_compose_binding.py` in the `Backend tests` CI job
- **THEN** the check exits 0 because the `api` service's only published port is `100.100.100.100:8000` and the `db` service publishes none; given a config where any port has no `host_ip` or `0.0.0.0`, or `db` publishes 5432, the script exits 1 and names the service

#### Scenario: Compose refuses to run without the Tailscale address
- **WHEN** `docker compose config` is run for `backend/docker-compose.yml` with `TAILSCALE_IP` unset
- **THEN** it exits non-zero with a message naming `TAILSCALE_IP`

### Requirement: NFR-02 No provider keys or provider calls in the app
The repository MUST NOT contain LLM provider keys, and the app code under `learnApp/` MUST NOT reference provider API hosts or provider key variables. The `Backend tests` CI job SHALL run `scripts/check_no_provider_keys.py` and fail when either appears.

#### Scenario: Provider host in the app fails the check
- **WHEN** `check_no_provider_keys.py` runs on a tree where a file under `learnApp/` contains `https://api.anthropic.com/v1/messages` or `ANTHROPIC_API_KEY`
- **THEN** it exits 1 and prints that file's path and line number

#### Scenario: Key-shaped string anywhere fails the check
- **WHEN** it runs on a tree where any tracked file outside `scripts/tests/fixtures/` contains `sk-ant-` followed by 20 or more key characters
- **THEN** it exits 1 and prints the path and line number without printing the key itself

#### Scenario: Clean tree passes
- **WHEN** it runs on the repository at the head of this change (with or without a `learnApp/` folder)
- **THEN** it exits 0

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
