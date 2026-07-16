package com.lestere.figurenote.core.platform

import com.lestere.figurenote.core.database.LocalDatabase
import com.lestere.figurenote.core.database.InMemoryLocalDatabase

interface PlatformCapabilities {
    val database: LocalDatabase
    val secureTokens: SecureTokenStore
    val glass: GlassRenderer
    val blur: BlurRenderer
    val digest: ContentDigest
    val oauth: OAuthLauncher
    val share: ShareGateway
    val files: FileGateway
    val network: NetworkMonitor
    val lifecycle: AppLifecycle
    val preferences: AppPreferences
}

interface SecureTokenStore {
    suspend fun readRefreshToken(): String?
    suspend fun writeRefreshToken(value: String?)
}

enum class GlassQuality { LiveRefraction, TranslucentBorder }

interface GlassRenderer {
    val quality: GlassQuality
    val supportsLiveRefraction: Boolean
}

object FallbackGlassRenderer : GlassRenderer {
    override val quality = GlassQuality.TranslucentBorder
    override val supportsLiveRefraction = false
}

interface BlurRenderer {
    val supportsLiveBlur: Boolean
}

object FallbackBlurRenderer : BlurRenderer {
    override val supportsLiveBlur = false
}

fun interface ContentDigest {
    fun sha256(value: String): String
}

fun interface OAuthLauncher {
    suspend fun launch(url: String): Boolean
}

fun interface ShareGateway {
    suspend fun share(text: String): Boolean
}

fun interface FileGateway {
    suspend fun exportMarkdown(suggestedName: String, markdown: String): Boolean
}

interface NetworkMonitor {
    val isOnline: Boolean
}

interface AppLifecycle {
    val isForeground: Boolean
}

class EphemeralSecureTokenStore : SecureTokenStore {
    private var token: String? = null

    override suspend fun readRefreshToken(): String? = token

    override suspend fun writeRefreshToken(value: String?) {
        token = value
    }
}

object CookieManagedTokenStore : SecureTokenStore {
    override suspend fun readRefreshToken(): String? = null
    override suspend fun writeRefreshToken(value: String?) = Unit
}

object AlwaysOnlineMonitor : NetworkMonitor {
    override val isOnline = true
}

object ForegroundLifecycle : AppLifecycle {
    override val isForeground = true
}

object LiveGlassRenderer : GlassRenderer {
    override val quality = GlassQuality.LiveRefraction
    override val supportsLiveRefraction = true
}

object LiveBlurRenderer : BlurRenderer {
    override val supportsLiveBlur = true
}

class DefaultPlatformCapabilities(
    override val database: LocalDatabase = InMemoryLocalDatabase(),
    override val secureTokens: SecureTokenStore = EphemeralSecureTokenStore(),
    override val glass: GlassRenderer = FallbackGlassRenderer,
    override val blur: BlurRenderer = FallbackBlurRenderer,
    override val digest: ContentDigest = OkioContentDigest,
    override val oauth: OAuthLauncher = OAuthLauncher { false },
    override val share: ShareGateway = ShareGateway { false },
    override val files: FileGateway = FileGateway { _, _ -> false },
    override val network: NetworkMonitor = AlwaysOnlineMonitor,
    override val lifecycle: AppLifecycle = ForegroundLifecycle,
    override val preferences: AppPreferences = AppPreferences(MemorySettings()),
) : PlatformCapabilities

expect fun createPlatformCapabilities(platformContext: Any? = null): PlatformCapabilities
