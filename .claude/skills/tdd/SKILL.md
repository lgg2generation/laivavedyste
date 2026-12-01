---
name: tdd
description: Test-first development for Learn to Unlock — where tests go and what a test worth keeping looks like. Use when building a feature or fixing a bug test-first, or writing tests for a spec scenario.
---

1. **Red:** write one test for one scenario, at the proposal's test seam, named after the requirement: `test_fr02_again_shortens_interval`, `fun fr05_gateLocksUntilSessionDone()`. Run it and see it fail for the right reason.
2. **Green:** the least code that passes. 3. **Refactor** with the test green.

Where tests go:
- `backend/tests/` — pytest. HTTP seams through FastAPI's `TestClient`; pure logic (FSRS, relevance threshold, gate rules) as plain functions. DB tests use the Postgres service in CI.
- `learnApp/src/commonTest/kotlin/` — `kotlin.test` for shared logic (gate rules, FSRS port, session builder, sync queue). Keep this logic in plain Kotlin classes without Android imports so it is testable on the JVM in CI (`./gradlew :learnApp:testDebugUnitTest`).
- Android-only code (AccessibilityService, WebView) is thin and delegates decisions to tested common code.

A test worth keeping fails when the scenario breaks and survives a refactor that keeps behaviour. Don't test private helpers, mocks of your own code, or framework behaviour.

Shared fixtures: FSRS has one JSON fixture (`backend/tests/fixtures/fsrs_cases.json`) that both the Python tests and the Kotlin port's tests read, so the two implementations can't drift.
