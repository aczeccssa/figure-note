package com.lestere.figurenote.server.activity

import com.lestere.figurenote.contract.activity.PrivateActivityDayDto
import com.lestere.figurenote.contract.activity.PrivateActivityDto
import com.lestere.figurenote.contract.activity.PublicActivityDayDto
import com.lestere.figurenote.contract.activity.PublicActivityDto
import com.lestere.figurenote.contract.common.ContractJson
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ActivityPrivacyTest {
    private val repository = FakeActivityRepository()
    private val service = ActivityService(
        repository,
        Clock.fixed(Instant.parse("2026-07-17T10:00:00Z"), ZoneOffset.UTC),
    )

    @Test
    fun privateActivityIncludesEveryCounter() = runSuspend {
        val result = service.privateActivity(UUID.fromString("10000000-0000-0000-0000-000000000001"))

        assertEquals(9, result.days.single().privateEdits)
        assertEquals(7, result.days.single().publicEdits)
        assertEquals(5, result.days.single().created)
        assertEquals(3, result.days.single().published)
    }

    @Test
    fun publicActivitySerializesOnlyPublicEditsAndPublished() = runSuspend {
        val result = requireNotNull(service.publicActivity("quiet-writer"))
        val encoded = ContractJson.encodeToString(result)

        assertTrue(encoded.contains("publicEdits"))
        assertTrue(encoded.contains("published"))
        assertFalse(encoded.contains("private", ignoreCase = true))
        assertFalse(encoded.contains("created", ignoreCase = true))
    }

    @Test
    fun publicSqlNeverSelectsPrivateCounters() {
        val sql = HibernateActivityRepository.PUBLIC_ACTIVITY_SQL.lowercase()

        assertTrue(sql.contains("public_edit_count"))
        assertTrue(sql.contains("published_count"))
        assertFalse(sql.contains("private_edit_count"))
        assertFalse(sql.contains("created_count"))
        assertTrue(sql.contains("exists"), sql)
        assertTrue(sql.contains("visibility = 'public'"), sql)
        assertTrue(sql.contains("deleted_at is null"), sql)
    }
}

private class FakeActivityRepository : ActivityRepository {
    override suspend fun privateActivity(
        ownerId: UUID,
        from: LocalDate,
        through: LocalDate,
    ): PrivateActivityDto = PrivateActivityDto(
        listOf(PrivateActivityDayDto("2026-07-17", 9, 7, 5, 3)),
    )

    override suspend fun publicActivity(
        handle: String,
        from: LocalDate,
        through: LocalDate,
    ): PublicActivityDto? = PublicActivityDto(
        listOf(PublicActivityDayDto("2026-07-17", 7, 3)),
    )
}

private fun <T> runSuspend(block: suspend () -> T): T =
    kotlinx.coroutines.runBlocking { block() }
