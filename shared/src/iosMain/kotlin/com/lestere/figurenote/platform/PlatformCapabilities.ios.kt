package com.lestere.figurenote.core.platform

import com.lestere.figurenote.core.database.InMemoryLocalDatabase
import com.lestere.figurenote.core.database.room.RoomLocalDatabase
import com.lestere.figurenote.core.database.room.buildFigureRoomDatabase

actual fun createPlatformCapabilities(platformContext: Any?): PlatformCapabilities =
    DefaultPlatformCapabilities(
        database = buildFigureRoomDatabase(platformContext)
            ?.let(::RoomLocalDatabase)
            ?: InMemoryLocalDatabase(),
        secureTokens = IosKeychainSecureTokenStore(),
        glass = LiveGlassRenderer,
        blur = LiveBlurRenderer,
    )
