package com.lestere.figurenote.server.persistence

import com.lestere.figurenote.server.config.AppConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class HibernateFactoryTest {
    @Test
    fun settingsUsePostgresAndValidateWithoutGeneratingSchema() {
        val settings = HibernateFactory.settings(
            AppConfig.fromEnvironment(validEnvironment()),
        )

        assertEquals(
            setOf(
                "jakarta.persistence.jdbc.url",
                "jakarta.persistence.jdbc.user",
                "jakarta.persistence.jdbc.password",
                "hibernate.dialect",
                "hibernate.hbm2ddl.auto",
                "jakarta.persistence.schema-generation.database.action",
            ),
            settings.propertyNames,
        )
        assertEquals(
            "postgresql://localhost:5432/figure_note",
            settings["jakarta.persistence.jdbc.url"],
        )
        assertEquals("figure_note", settings["jakarta.persistence.jdbc.user"])
        assertEquals("database-secret", settings["jakarta.persistence.jdbc.password"])
        assertEquals(
            "org.hibernate.dialect.PostgreSQLDialect",
            settings["hibernate.dialect"],
        )
        assertEquals("validate", settings["hibernate.hbm2ddl.auto"])
        assertEquals(
            "none",
            settings["jakarta.persistence.schema-generation.database.action"],
        )
        assertFalse(settings.toString().contains("database-secret"))
        assertFalse(settings.toString().contains("figure_note"))
    }

    private fun validEnvironment() = mapOf(
        "FIGURE_NOTE_DATABASE_URL" to "jdbc:postgresql://localhost:5432/figure_note",
        "FIGURE_NOTE_DATABASE_USER" to "figure_note",
        "FIGURE_NOTE_DATABASE_PASSWORD" to "database-secret",
        "FIGURE_NOTE_JWT_PRIVATE_KEY" to "private-key",
        "FIGURE_NOTE_JWT_PUBLIC_KEY" to "public-key",
        "FIGURE_NOTE_ALLOWED_ORIGINS" to "https://notes.example.com",
        "FIGURE_NOTE_PUBLIC_WEB_URL" to "https://notes.example.com",
        "FIGURE_NOTE_GOOGLE_CLIENT_ID" to "google-client-id",
        "FIGURE_NOTE_GOOGLE_CLIENT_SECRET" to "google-client-secret",
        "FIGURE_NOTE_GOOGLE_REDIRECT_URI" to
            "https://api.example.com/v1/auth/google/callback",
    )
}
