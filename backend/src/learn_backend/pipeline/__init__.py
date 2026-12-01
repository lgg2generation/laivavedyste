"""News pipeline: fetch, extract, score and draft queued items (FR-13).

Keep this module free of imports: the API imports `pipeline.urls`, and must
never load `pipeline.fetch` (SEC-03).
"""
