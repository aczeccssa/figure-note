package com.lestere.figurenote.core.database.room

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers

actual fun buildFigureRoomDatabase(platformContext: Any?): FigureRoomDatabase? {
    val context = platformContext as? Context ?: return null
    val databaseFile = context.getDatabasePath("figure-note.db")
    databaseFile.parentFile?.mkdirs()
    return Room.databaseBuilder<FigureRoomDatabase>(databaseFile.absolutePath)
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
        .build()
}
