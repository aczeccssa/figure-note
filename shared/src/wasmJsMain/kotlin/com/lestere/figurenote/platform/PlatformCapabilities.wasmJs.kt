package com.lestere.figurenote.core.platform

import com.lestere.figurenote.core.database.WasmLocalDatabase

actual fun createPlatformCapabilities(platformContext: Any?): PlatformCapabilities = DefaultPlatformCapabilities(
    database = WasmLocalDatabase(),
    secureTokens = CookieManagedTokenStore,
    glass = FallbackGlassRenderer,
    blur = FallbackBlurRenderer,
)
