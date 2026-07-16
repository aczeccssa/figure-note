package com.lestere.figurenote.feature.activity

import com.lestere.figurenote.contract.activity.PrivateActivityDayDto
import com.lestere.figurenote.contract.activity.PrivateActivityDto
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

class ActivityScreenTest {
    @Test
    fun mapperDerivesSummaryHeatmapAndThirtyDayTrendFromDayCounters() {
        val activity = PrivateActivityDto(
            days = listOf(
                PrivateActivityDayDto(
                    date = "2026-06-01",
                    privateEdits = 2,
                    publicEdits = 1,
                    created = 1,
                    published = 0,
                ),
                PrivateActivityDayDto(
                    date = "2026-06-29",
                    privateEdits = 3,
                    publicEdits = 4,
                    created = 2,
                    published = 1,
                ),
                PrivateActivityDayDto(
                    date = "2026-06-30",
                    privateEdits = 0,
                    publicEdits = 2,
                    created = 0,
                    published = 2,
                ),
            ),
        )

        val mapped = mapPrivateActivity(activity, through = LocalDate(2026, 6, 30))

        assertEquals(ActivitySummary(edits = 12, created = 3, published = 3), mapped.summary)
        assertEquals(3, mapped.heatmap.getValue(LocalDate(2026, 6, 1)))
        assertEquals(7, mapped.heatmap.getValue(LocalDate(2026, 6, 29)))
        assertEquals(2, mapped.heatmap.getValue(LocalDate(2026, 6, 30)))
        assertEquals(30, mapped.trend.size)
        assertEquals(LocalDate(2026, 6, 1), mapped.trend.first().date)
        assertEquals(LocalDate(2026, 6, 30), mapped.trend.last().date)
        assertEquals(ActivityTrendPoint(LocalDate(2026, 6, 28), 0, 0), mapped.trend[27])
        assertEquals(ActivityTrendPoint(LocalDate(2026, 6, 29), 2, 1), mapped.trend[28])
        assertEquals(ActivityTrendPoint(LocalDate(2026, 6, 30), 0, 2), mapped.trend[29])
    }

    @Test
    fun mapperSkipsMalformedDatesAndNeverTurnsInvalidCountersIntoActivity() {
        val mapped = mapPrivateActivity(
            PrivateActivityDto(
                listOf(
                    PrivateActivityDayDto("not-a-date", 99, 99, 99, 99),
                    PrivateActivityDayDto("2026-07-17", -1, -2, -3, -4),
                ),
            ),
            through = LocalDate(2026, 7, 17),
        )

        assertEquals(ActivitySummary(0, 0, 0), mapped.summary)
        assertEquals(0, mapped.heatmap.getValue(LocalDate(2026, 7, 17)))
        assertEquals(ActivityTrendPoint(LocalDate(2026, 7, 17), 0, 0), mapped.trend.last())
    }
}
