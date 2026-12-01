"""Explain-it-back grading (FR-24).

`prompts` is stdlib only and safe for the API to import (`suggested_rating`).
`run` calls the model and is loaded only by the `grader` process; the API must
never import it (NFR-01, `scripts/check_llm_boundary.py`).
"""
