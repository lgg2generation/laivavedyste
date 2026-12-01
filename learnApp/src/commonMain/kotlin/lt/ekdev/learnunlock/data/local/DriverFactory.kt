package lt.ekdev.learnunlock.data.local

import app.cash.sqldelight.db.SqlDriver

/** Opens the app's `learn.db` with [lt.ekdev.learnunlock.db.LearnDatabase]'s schema (FR-10). */
expect class DriverFactory {
    fun create(): SqlDriver
}
