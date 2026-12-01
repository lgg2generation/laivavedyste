package lt.ekdev.learnunlock.data.local

import android.content.Context
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import lt.ekdev.learnunlock.db.LearnDatabase

actual class DriverFactory(private val context: Context) {
    actual fun create(): SqlDriver = AndroidSqliteDriver(LearnDatabase.Schema, context, "learn.db")
}
