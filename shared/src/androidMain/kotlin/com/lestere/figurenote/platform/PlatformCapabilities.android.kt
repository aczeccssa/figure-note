package com.lestere.figurenote.core.platform

import android.content.Context
import com.lestere.figurenote.core.database.InMemoryLocalDatabase
import com.lestere.figurenote.core.database.room.RoomLocalDatabase
import com.lestere.figurenote.core.database.room.buildFigureRoomDatabase

actual fun createPlatformCapabilities(platformContext: Any?): PlatformCapabilities =
    DefaultPlatformCapabilities(
        database = buildFigureRoomDatabase(platformContext)
            ?.let(::RoomLocalDatabase)
            ?: InMemoryLocalDatabase(),
        secureTokens = AndroidKeystoreSecureTokenStore(
            requireNotNull(platformContext as? Context) {
                "Android platform capabilities require an application Context"
            }.applicationContext,
        ),
        glass = LiveGlassRenderer,
        blur = LiveBlurRenderer,
    )
