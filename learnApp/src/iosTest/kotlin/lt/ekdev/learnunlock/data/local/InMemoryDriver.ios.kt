package lt.ekdev.learnunlock.data.local

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.native.NativeSqliteDriver
import lt.ekdev.learnunlock.db.LearnDatabase

private var counter = 0

// A unique name per driver, so two tests never share an in-memory database.
actual fun inMemoryDriver(): SqlDriver =
    NativeSqliteDriver(
        schema = LearnDatabase.Schema,
        name = "learn-test-${++counter}.db",
        onConfiguration = { it.copy(inMemory = true) },
    )
