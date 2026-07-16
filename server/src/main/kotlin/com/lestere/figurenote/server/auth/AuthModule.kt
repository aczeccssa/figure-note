package com.lestere.figurenote.server.auth

import com.lestere.figurenote.server.config.AppConfig
import io.vertx.core.Vertx
import io.vertx.ext.web.Router
import org.hibernate.reactive.mutiny.Mutiny
import java.time.Duration

/** Injectable authentication composition root; callers decide when and where to install its routes. */
class AuthModule private constructor(
    val repository: AuthRepository,
    val passwordHasher: PasswordHasher,
    val jwtIssuer: JwtIssuer,
    val refreshTokenService: RefreshTokenService,
    val authService: AuthService,
    val googleOidcService: GoogleOidcService,
    val authMiddleware: AuthMiddleware,
    val routes: AuthRoutes,
    private val passwordExecutor: VertxBlockingExecutor,
) : AutoCloseable {
    val routeInstaller: (Router) -> Unit = routes::install

    override fun close() {
        passwordExecutor.close()
    }

    companion object {
        fun create(
            vertx: Vertx,
            sessionFactory: Mutiny.SessionFactory,
            config: AppConfig,
            googleIdentityVerifier: GoogleIdentityVerifier,
            allowedReturnUris: Set<String>,
            jwtIssuerName: String = "figure-note",
            jwtAudience: String = "figure-note-clients",
            passwordParameters: Argon2Parameters = Argon2Parameters(),
            passwordWorkerPoolSize: Int = 2,
        ): AuthModule {
            require(allowedReturnUris.isNotEmpty()) {
                "At least one browser or native OAuth return URI must be configured"
            }
            val repository = HibernateReactiveAuthRepository(sessionFactory)
            val executor = VertxBlockingExecutor(
                vertx = vertx,
                poolSize = passwordWorkerPoolSize,
            )
            try {
                val passwordHasher = Argon2PasswordHasher(executor, passwordParameters)
                val jwtIssuer = JwtIssuer(
                    vertx = vertx,
                    privateKeyPem = config.jwtPrivateKey,
                    publicKeyPem = config.jwtPublicKey,
                    issuer = jwtIssuerName,
                    audience = jwtAudience,
                    accessTtl = Duration.ofMinutes(config.accessTokenMinutes.toLong()),
                )
                val refreshTokens = RefreshTokenService(
                    repository = repository,
                    refreshTtl = Duration.ofDays(config.refreshTokenDays.toLong()),
                )
                val authService = AuthService(
                    repository = repository,
                    passwordHasher = passwordHasher,
                    refreshTokens = refreshTokens,
                    accessTokens = jwtIssuer,
                )
                val oidcConfig = GoogleOidcConfig(
                    clientId = config.googleClientId,
                    redirectUri = config.googleRedirectUri,
                )
                val google = GoogleOidcService(
                    repository = repository,
                    identityVerifier = googleIdentityVerifier,
                    onboardingTokens = JwtGoogleOnboardingTokenCodec(
                        jwtIssuer = jwtIssuer,
                        ttl = oidcConfig.onboardingTtl,
                    ),
                    sessions = authService,
                    returnUriPolicy = AllowedReturnUriPolicy(allowedReturnUris),
                    config = oidcConfig,
                )
                val authMiddleware = AuthMiddleware(jwtIssuer)
                val routes = AuthRoutes(
                    auth = authService,
                    google = google,
                    authMiddleware = authMiddleware,
                    refreshCookieMaxAge = Duration.ofDays(config.refreshTokenDays.toLong()),
                )
                return AuthModule(
                    repository = repository,
                    passwordHasher = passwordHasher,
                    jwtIssuer = jwtIssuer,
                    refreshTokenService = refreshTokens,
                    authService = authService,
                    googleOidcService = google,
                    authMiddleware = authMiddleware,
                    routes = routes,
                    passwordExecutor = executor,
                )
            } catch (failure: Throwable) {
                executor.close()
                throw failure
            }
        }
    }
}
