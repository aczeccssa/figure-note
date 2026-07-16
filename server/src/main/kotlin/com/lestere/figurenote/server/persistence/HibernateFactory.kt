package com.lestere.figurenote.server.persistence

import com.lestere.figurenote.server.config.AppConfig
import com.lestere.figurenote.server.notes.NotesMappings
import io.smallrye.mutiny.Uni
import io.vertx.core.Future
import io.vertx.core.Vertx
import io.vertx.kotlin.coroutines.coAwait
import org.hibernate.cfg.AvailableSettings
import org.hibernate.cfg.Configuration
import org.hibernate.dialect.PostgreSQLDialect
import org.hibernate.reactive.mutiny.Mutiny
import org.hibernate.reactive.provider.ReactiveServiceRegistryBuilder
import org.hibernate.reactive.vertx.VertxInstance

class HibernateFactory private constructor(
    val sessionFactory: Mutiny.SessionFactory,
) : AutoCloseable {
    fun validateRequiredSchema(): Uni<Void> =
        RequiredSchemaValidator(sessionFactory).validate()

    suspend fun isReady(): Boolean {
        val result = Future.fromCompletionStage(
            sessionFactory.withSession { session ->
                session.createNativeQuery("select 1", Int::class.javaObjectType)
                    .getSingleResult()
            }.subscribeAsCompletionStage(),
        ).coAwait()
        return result == 1
    }

    override fun close() {
        if (sessionFactory.isOpen) sessionFactory.close()
    }

    companion object {
        fun settings(config: AppConfig): HibernateSettings = HibernateSettings(
            linkedMapOf(
                AvailableSettings.JAKARTA_JDBC_URL to config.hibernateDatabaseUrl,
                AvailableSettings.JAKARTA_JDBC_USER to config.databaseUser,
                AvailableSettings.JAKARTA_JDBC_PASSWORD to config.databasePassword,
                AvailableSettings.DIALECT to PostgreSQLDialect::class.java.name,
                // RequiredSchemaValidator is authoritative until ORM mappings exist.
                AvailableSettings.HBM2DDL_AUTO to "none",
            ),
        )

        fun create(vertx: Vertx, config: AppConfig): HibernateFactory {
            val settings = settings(config)
            val configuration = Configuration()
            settings.asMap().forEach(configuration::setProperty)
            NotesMappings.annotatedClasses.forEach(configuration::addAnnotatedClass)
            val registry = ReactiveServiceRegistryBuilder()
                .applySettings(configuration.properties)
                .addService(VertxInstance::class.java, VertxInstance { vertx })
                .build()
            val sessionFactory = BootstrapResource(
                resource = registry,
                destroy = ReactiveServiceRegistryBuilder::destroy,
            ).build { serviceRegistry ->
                configuration.buildSessionFactory(serviceRegistry)
                    .unwrap(Mutiny.SessionFactory::class.java)
            }
            return HibernateFactory(sessionFactory)
        }
    }
}

internal class BootstrapResource<R>(
    private val resource: R,
    private val destroy: (R) -> Unit,
) {
    fun <T> build(block: (R) -> T): T = try {
        block(resource)
    } catch (failure: Throwable) {
        try {
            destroy(resource)
        } catch (cleanupFailure: Throwable) {
            if (cleanupFailure !== failure) failure.addSuppressed(cleanupFailure)
        }
        throw failure
    }
}

class HibernateSettings internal constructor(
    private val values: Map<String, String>,
) {
    val propertyNames: Set<String>
        get() = values.keys

    operator fun get(name: String): String? = values[name]

    internal fun asMap(): Map<String, String> = values

    override fun toString(): String = "HibernateSettings(propertyNames=${values.keys})"
}
