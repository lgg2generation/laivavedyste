package lt.ekdev.learnunlock.data.local

import app.cash.sqldelight.db.SqlDriver

/** A fresh, empty in-memory database with [lt.ekdev.learnunlock.db.LearnDatabase]'s schema. */
expect fun inMemoryDriver(): SqlDriver
