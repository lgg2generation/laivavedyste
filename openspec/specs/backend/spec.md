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
Backend secrets (database password, API token hashes) SHALL come only from environment variables. `backend/.env.example` SHALL list every variable with placeholder values, and `.env` files MUST be ignored by git. Secret values MUST NOT appear in code, compose files or the Docker image; tests MAY contain only a fixed CI-only token.

#### Scenario: .env is ignored
- **WHEN** `git check-ignore backend/.env` and `git check-ignore .env` are run in the repository
- **THEN** both exit 0, and `git check-ignore backend/.env.example` exits 1

#### Scenario: Example lists every variable
- **WHEN** the variable names in `backend/.env.example` are compared with every `${VAR}` referenced in `backend/docker-compose.yml`
- **THEN** every referenced variable appears in `.env.example`

#### Scenario: Compose takes secrets from env
- **WHEN** `backend/docker-compose.yml` is read
- **THEN** `POSTGRES_PASSWORD` and `API_TOKENS` appear only as `${…}` references, never as literal values

#### Scenario: Image carries no env file
- **WHEN** the `Backend tests` CI job builds the image after writing a `backend/.env` containing `SECRET_MARKER=1`
- **THEN** `docker run --rm learn-backend sh -c '! grep -rqs SECRET_MARKER /app && ! find / -xdev -name .env 2>/dev/null | grep -q .'` exits 0 because `.dockerignore` excludes `.env`, and the job deletes `backend/.env` afterwards
