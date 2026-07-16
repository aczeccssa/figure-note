package com.lestere.figurenote.server.activity

import com.lestere.figurenote.contract.activity.PrivateActivityDto
import com.lestere.figurenote.contract.activity.PublicActivityDto
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

class ActivityService(
    private val repository: ActivityRepository,
    private val clock: Clock = Clock.systemUTC(),
    private val historyDays: Long = DEFAULT_HISTORY_DAYS,
) : PublicActivityProvider {
    init {
        require(historyDays > 0)
    }

    suspend fun privateActivity(ownerId: UUID): PrivateActivityDto {
        val through = LocalDate.now(clock)
        return repository.privateActivity(ownerId, through.minusDays(historyDays - 1), through)
    }

    override suspend fun publicActivity(handle: String): PublicActivityDto? {
        val through = LocalDate.now(clock)
        return repository.publicActivity(
            handle = handle.trim().lowercase(),
            from = through.minusDays(historyDays - 1),
            through = through,
        )
    }

    companion object {
        const val DEFAULT_HISTORY_DAYS = 365L
    }
}
