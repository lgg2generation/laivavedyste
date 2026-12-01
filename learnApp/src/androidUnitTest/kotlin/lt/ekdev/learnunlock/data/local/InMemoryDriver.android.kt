package lt.ekdev.learnunlock.data.local

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import lt.ekdev.learnunlock.db.LearnDatabase

actual fun inMemoryDriver(): SqlDriver =
    JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { LearnDatabase.Schema.create(it) }
