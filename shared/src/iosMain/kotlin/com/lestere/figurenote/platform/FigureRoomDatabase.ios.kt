package com.lestere.figurenote.core.database.room

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import platform.Foundation.NSHomeDirectory

actual fun buildFigureRoomDatabase(platformContext: Any?): FigureRoomDatabase? =
    Room.databaseBuilder<FigureRoomDatabase>("${NSHomeDirectory()}/Documents/figure-note.db")
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .build()
