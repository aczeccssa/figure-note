package com.lestere.figurenote.core

import com.lestere.figurenote.contract.activity.PrivateActivityDto
import com.lestere.figurenote.contract.auth.AuthSessionDto
import com.lestere.figurenote.contract.auth.LoginRequest
import com.lestere.figurenote.contract.auth.RefreshRequest
import com.lestere.figurenote.contract.auth.RegisterRequest
import com.lestere.figurenote.core.data.AuthRemoteDataSource
import com.lestere.figurenote.core.data.NoteRepository
import com.lestere.figurenote.core.data.PublicRemoteDataSource
import com.lestere.figurenote.core.data.SyncRemoteDataSource
import com.lestere.figurenote.core.model.Account
import com.lestere.figurenote.core.model.Session
import com.lestere.figurenote.core.network.ApiClient
import com.lestere.figurenote.core.network.SessionAuthenticator
import com.lestere.figurenote.core.network.createPlatformHttpClient
import com.lestere.figurenote.core.network.platformNetworkConfiguration
import com.lestere.figurenote.core.platform.FigureId
import com.lestere.figurenote.core.platform.PlatformCapabilities
import com.lestere.figurenote.core.platform.platformNowMillis
import com.lestere.figurenote.core.sync.NetworkSyncTransport
import com.lestere.figurenote.core.sync.SyncEngine
import io.ktor.client.HttpClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class AppContainer private constructor(
    val capabilities: PlatformCapabilities,
    val notes: NoteRepository,
    val public: PublicRemoteDataSource,
    val sessions: SessionManager,
    private val apiClient: ApiClient,
    private val syncTransport: NetworkSyncTransport,
    private val httpClient: HttpClient,
) : AutoCloseable {
    fun syncEngine(ownerId: String): SyncEngine = SyncEngine(
        database = capabilities.database,
        transport = syncTransport,
        ownerId = ownerId,
        idGenerator = FigureId::next,
        now = ::platformNowMillis,
    )

    suspend fun privateActivity(): PrivateActivityDto = apiClient.get("me/activity")

    override fun close() {
        httpClient.close()
        (capabilities.database as? AutoCloseable)?.close()
    }

    companion object {
        fun create(
            capabilities: PlatformCapabilities,
            platformContext: Any? = null,
        ): AppContainer {
            val httpClient = createPlatformHttpClient()
            val network = platformNetworkConfiguration(platformContext)
            val mutableSession = MutableStateFlow<Session?>(null)
            lateinit var sessionManager: SessionManager
            lateinit var authRemote: AuthRemoteDataSource
            val authenticator = SessionAuthenticator {
                sessionManager.refreshForRequest()
            }
            val apiClient = ApiClient(
                client = httpClient,
                baseUrl = network.apiBaseUrl,
                clientName = network.clientMode,
                accessToken = { mutableSession.value?.accessToken },
                authenticator = authenticator,
            )
            authRemote = AuthRemoteDataSource(apiClient)
            sessionManager = SessionManager(
                capabilities = capabilities,
                remote = authRemote,
                mutableSession = mutableSession,
                authenticator = authenticator,
            )
            return AppContainer(
                capabilities = capabilities,
                notes = NoteRepository(
                    database = capabilities.database,
                    idGenerator = FigureId::next,
                    now = ::platformNowMillis,
                ),
                public = PublicRemoteDataSource(apiClient),
                sessions = sessionManager,
                apiClient = apiClient,
                syncTransport = NetworkSyncTransport(SyncRemoteDataSource(apiClient)),
                httpClient = httpClient,
            )
        }
    }
}

class SessionManager internal constructor(
    private val capabilities: PlatformCapabilities,
    private val remote: AuthRemoteDataSource,
    private val mutableSession: MutableStateFlow<Session?>,
    private val authenticator: SessionAuthenticator,
) {
    val session: StateFlow<Session?> = mutableSession.asStateFlow()

    suspend fun restore(): Session? = runCatching { refreshSession() }
        .getOrElse {
            capabilities.secureTokens.writeRefreshToken(null)
            apply(null)
            null
        }

    suspend fun login(email: String, password: String): Session = apply(
        remote.login(LoginRequest(email = email.trim().lowercase(), password = password)),
    )

    suspend fun register(
        email: String,
        password: String,
        handle: String,
        displayName: String,
    ): Session = apply(
        remote.register(
            RegisterRequest(
                email = email.trim().lowercase(),
                password = password,
                handle = handle.trim().lowercase(),
                displayName = displayName.trim(),
            ),
        ),
    )

    suspend fun logout() {
        val refreshToken = capabilities.secureTokens.readRefreshToken()
        try {
            remote.logout(RefreshRequest(refreshToken))
        } finally {
            capabilities.secureTokens.writeRefreshToken(null)
            apply(null)
        }
    }

    internal suspend fun refreshForRequest(): String? = runCatching {
        refreshSession().accessToken
    }.getOrElse {
        capabilities.secureTokens.writeRefreshToken(null)
        apply(null)
        null
    }

    private suspend fun refreshSession(): Session = apply(
        remote.refresh(RefreshRequest(capabilities.secureTokens.readRefreshToken())),
    )

    private suspend fun apply(dto: AuthSessionDto): Session {
        capabilities.secureTokens.writeRefreshToken(dto.refreshToken)
        return Session(
            account = Account(
                id = dto.user.id,
                email = dto.user.email,
                handle = dto.user.handle,
                displayName = dto.user.displayName,
                avatarUrl = dto.user.avatarUrl,
                googleConnected = dto.user.googleConnected,
            ),
            accessToken = dto.accessToken,
            accessTokenExpiresAt = platformNowMillis() + dto.expiresInSeconds * 1_000,
        ).also(::apply)
    }

    private fun apply(value: Session?) {
        mutableSession.value = value
        authenticator.updateToken(value?.accessToken)
    }
}
