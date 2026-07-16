package com.lestere.figurenote.core.database.room

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers

actual fun buildFigureRoomDatabase(platformContext: Any?): FigureRoomDatabase? {
    val directory = Path.of(System.getProperty("user.home"), ".figure-note")
    Files.createDirectories(directory)
    return Room.databaseBuilder<FigureRoomDatabase>(directory.resolve("figure-note.db").toString())
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
        .build()
}
