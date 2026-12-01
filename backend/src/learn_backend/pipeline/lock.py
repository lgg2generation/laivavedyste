"""The pipeline run lock: a session-level Postgres advisory lock (FR-13).

Session-level locks belong to a database connection, not a transaction, so
the worker holds them on a dedicated connection and releases them in a
`finally` block; closing the connection releases them too.
"""

from sqlalchemy import Connection, text

# Fixed key for "the news pipeline is running" (any 64-bit integer, unique in this DB).
RUN_LOCK_KEY = 7_406_355_913_270_001


def acquire_run_lock(connection: Connection) -> bool:
    """True if this connection now holds the run lock; False if another one does."""
    return bool(
        connection.execute(
            text("SELECT pg_try_advisory_lock(:key)"), {"key": RUN_LOCK_KEY}
        ).scalar_one()
    )


def release_run_lock(connection: Connection) -> None:
    connection.execute(text("SELECT pg_advisory_unlock(:key)"), {"key": RUN_LOCK_KEY})
