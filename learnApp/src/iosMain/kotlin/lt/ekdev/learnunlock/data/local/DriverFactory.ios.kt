package lt.ekdev.learnunlock.data.local

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.native.NativeSqliteDriver
import lt.ekdev.learnunlock.db.LearnDatabase

actual class DriverFactory {
    actual fun create(): SqlDriver = NativeSqliteDriver(LearnDatabase.Schema, "learn.db")
}
