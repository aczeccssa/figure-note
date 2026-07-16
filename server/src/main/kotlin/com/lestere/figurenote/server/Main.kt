package com.lestere.figurenote.server

import com.lestere.figurenote.server.activity.ActivityRoutes
import com.lestere.figurenote.server.activity.ActivityService
import com.lestere.figurenote.server.activity.HibernateActivityRepository
import com.lestere.figurenote.server.auth.AuthContext
import com.lestere.figurenote.server.auth.AuthModule
import com.lestere.figurenote.server.auth.GoogleNetworkIdentityVerifier
import com.lestere.figurenote.server.auth.GoogleOidcConfig
import com.lestere.figurenote.server.config.AppConfig
import com.lestere.figurenote.server.http.RouterFactory
import com.lestere.figurenote.server.notes.HibernateNoteRepository
import com.lestere.figurenote.server.persistence.HibernateFactory
import com.lestere.figurenote.server.publicfeed.HibernatePublicRepository
import com.lestere.figurenote.server.publicfeed.PublicCursorCodec
import com.lestere.figurenote.server.publicfeed.PublicRoutes
import com.lestere.figurenote.server.publicfeed.PublicService
import com.lestere.figurenote.server.sync.AuthenticatedOwnerResolver
import com.lestere.figurenote.server.sync.SyncCursorCodec
import com.lestere.figurenote.server.sync.SyncRoutes
import com.lestere.figurenote.server.sync.SyncService
import io.vertx.core.Context
import io.vertx.core.Future
import io.vertx.core.Vertx
import io.vertx.core.http.HttpServer
import io.vertx.ext.web.Router
import io.vertx.ext.web.client.WebClient
import java.util.concurrent.ExecutionException

fun main() {
    val server = FigureNoteServer.start(AppConfig.fromEnvironment())
    try {
        Runtime.getRuntime().addShutdownHook(
            Thread(server::close, "figure-note-shutdown"),
        )
    } catch (failure: Throwable) {
        try {
            server.close()
        } catch (cleanupFailure: Throwable) {
            failure.addSuppressed(cleanupFailure)
        }
        throw failure
    }
}

class FigureNoteServer private constructor(
    private val vertx: Vertx,
    private val httpServer: HttpServer,
    private val application: FigureNoteApplication,
    private val hibernateFactory: HibernateFactory,
) : AutoCloseable {
    private val shutdown = ShutdownCoordinator(
        listOf(
            httpServer::close,
            { closeFuture(application) },
            {
                try {
                    hibernateFactory.close()
                    Future.succeededFuture()
                } catch (failure: Throwable) {
                    Future.failedFuture(failure)
                }
            },
            vertx::close,
        ),
    )

    val actualPort: Int
        get() = httpServer.actualPort()

    suspend fun isReady(): Boolean = hibernateFactory.isReady()

    fun closeAsync(): Future<Void> = shutdown.closeAsync()

    override fun close() {
        check(!Context.isOnEventLoopThread()) {
            "FigureNoteServer.close() cannot block an event-loop thread; use closeAsync()"
        }
        await(closeAsync())
    }

    companion object {
        fun start(config: AppConfig): FigureNoteServer {
            check(!Context.isOnEventLoopThread()) {
                "FigureNoteServer.start() cannot block an event-loop thread"
            }
            val vertx = Vertx.vertx()
            val hibernateFactory = try {
                HibernateFactory.create(vertx, config)
            } catch (failure: Throwable) {
                attachCleanupFailure(failure) { await(vertx.close()) }
                throw failure
            }
            return start(config, vertx, hibernateFactory)
        }

        internal fun start(
            config: AppConfig,
            vertx: Vertx,
            hibernateFactory: HibernateFactory,
        ): FigureNoteServer {
            try {
                hibernateFactory.validateRequiredSchema().await().indefinitely()
                val application = FigureNoteApplication.create(
                    vertx = vertx,
                    hibernateFactory = hibernateFactory,
                    config = config,
                )
                val router = RouterFactory(
                    vertx = vertx,
                    allowedOrigins = config.allowedOrigins,
                    readinessProbe = hibernateFactory::isReady,
                    installers = application.installers,
                ).create()
                try {
                    val httpServer = vertx.createHttpServer()
                        .requestHandler(router)
                        .listen(config.httpPort, config.httpHost)
                        .let(::await)
                    return FigureNoteServer(vertx, httpServer, application, hibernateFactory)
                } catch (failure: Throwable) {
                    attachCleanupFailure(failure, application::close)
                    throw failure
                }
            } catch (failure: Throwable) {
                attachCleanupFailure(failure, hibernateFactory::close)
                attachCleanupFailure(failure) { await(vertx.close()) }
                throw failure
            }
        }

        private fun attachCleanupFailure(
            original: Throwable,
            cleanup: () -> Unit,
        ) {
            try {
                cleanup()
            } catch (cleanupFailure: Throwable) {
                original.addSuppressed(cleanupFailure)
            }
        }

        private fun <T> await(future: Future<T>): T = try {
            future.toCompletionStage().toCompletableFuture().get()
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        }

        private fun closeFuture(resource: AutoCloseable): Future<Void> = try {
            resource.close()
            Future.succeededFuture()
        } catch (failure: Throwable) {
            Future.failedFuture(failure)
        }
    }
}

internal class FigureNoteApplication private constructor(
    val installers: List<(Router) -> Unit>,
    private val resources: List<AutoCloseable>,
) : AutoCloseable {
    override fun close() {
        var failure: Throwable? = null
        resources.forEach { resource ->
            try {
                resource.close()
            } catch (closeFailure: Throwable) {
                val existing = failure
                if (existing == null) {
                    failure = closeFailure
                } else if (closeFailure !== existing) {
                    existing.addSuppressed(closeFailure)
                }
            }
        }
        failure?.let { throw it }
    }

    companion object {
        fun create(
            vertx: Vertx,
            hibernateFactory: HibernateFactory,
            config: AppConfig,
        ): FigureNoteApplication {
            val webClient = WebClient.create(vertx)
            var authModule: AuthModule? = null
            try {
                val oidcConfig = GoogleOidcConfig(
                    clientId = config.googleClientId,
                    redirectUri = config.googleRedirectUri,
                )
                val googleVerifier = GoogleNetworkIdentityVerifier(
                    webClient = webClient,
                    config = oidcConfig,
                    clientSecret = config.googleClientSecret,
                )
                val auth = AuthModule.create(
                    vertx = vertx,
                    sessionFactory = hibernateFactory.sessionFactory,
                    config = config,
                    googleIdentityVerifier = googleVerifier,
                    allowedReturnUris = config.oauthReturnUris,
                )
                authModule = auth

                val secret = config.cursorHmacSecret.encodeToByteArray()
                val activityService = ActivityService(
                    HibernateActivityRepository(hibernateFactory.sessionFactory),
                )
                val ownerResolver = AuthenticatedOwnerResolver { context ->
                    AuthContext.requireUserId(context)
                }
                val syncRoutes = SyncRoutes(
                    service = SyncService(
                        repository = HibernateNoteRepository(hibernateFactory.sessionFactory),
                        cursorCodec = SyncCursorCodec(secret),
                    ),
                    ownerResolver = ownerResolver,
                )
                val publicRoutes = PublicRoutes(
                    PublicService(
                        repository = HibernatePublicRepository(hibernateFactory.sessionFactory),
                        activityProvider = activityService,
                        cursorCodec = PublicCursorCodec(secret),
                    ),
                )
                val activityRoutes = ActivityRoutes(activityService, ownerResolver)

                return FigureNoteApplication(
                    installers = listOf(
                        auth.routeInstaller,
                        { router ->
                            router.route("/v1/sync/*").handler(auth.authMiddleware.handler())
                            router.get("/v1/me/activity").handler(auth.authMiddleware.handler())
                            syncRoutes.install(router)
                            publicRoutes.install(router)
                            activityRoutes.install(router)
                        },
                    ),
                    resources = listOf(
                        auth,
                        AutoCloseable(webClient::close),
                    ),
                )
            } catch (failure: Throwable) {
                authModule?.let { auth ->
                    try {
                        auth.close()
                    } catch (cleanupFailure: Throwable) {
                        failure.addSuppressed(cleanupFailure)
                    }
                }
                try {
                    webClient.close()
                } catch (cleanupFailure: Throwable) {
                    failure.addSuppressed(cleanupFailure)
                }
                throw failure
            }
        }
    }
}
