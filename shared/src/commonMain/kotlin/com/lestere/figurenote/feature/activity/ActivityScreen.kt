package com.lestere.figurenote.feature.activity

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import com.kizitonwose.calendar.compose.HeatMapCalendar
import com.kizitonwose.calendar.compose.heatmapcalendar.rememberHeatMapCalendarState
import com.lestere.figurenote.contract.activity.PrivateActivityDto
import com.lestere.figurenote.core.design.GlassSurface
import ir.ehsannarmani.compose_charts.LineChart
import ir.ehsannarmani.compose_charts.models.Line
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.YearMonth
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

internal data class ActivitySummary(
    val edits: Int,
    val created: Int,
    val published: Int,
)

internal data class ActivityTrendPoint(
    val date: LocalDate,
    val created: Int,
    val published: Int,
)

internal data class ActivityUiData(
    val summary: ActivitySummary,
    val heatmap: Map<LocalDate, Int>,
    val trend: List<ActivityTrendPoint>,
)

private data class DayCounters(
    val privateEdits: Int,
    val publicEdits: Int,
    val created: Int,
    val published: Int,
) {
    operator fun plus(other: DayCounters) = DayCounters(
        privateEdits = privateEdits + other.privateEdits,
        publicEdits = publicEdits + other.publicEdits,
        created = created + other.created,
        published = published + other.published,
    )
}

internal fun mapPrivateActivity(
    activity: PrivateActivityDto,
    through: LocalDate,
): ActivityUiData {
    val countersByDate = linkedMapOf<LocalDate, DayCounters>()
    activity.days.forEach { day ->
        val date = runCatching { LocalDate.parse(day.date) }.getOrNull() ?: return@forEach
        val counters = DayCounters(
            privateEdits = day.privateEdits.coerceAtLeast(0),
            publicEdits = day.publicEdits.coerceAtLeast(0),
            created = day.created.coerceAtLeast(0),
            published = day.published.coerceAtLeast(0),
        )
        countersByDate[date] = countersByDate[date]?.plus(counters) ?: counters
    }
    val summary = countersByDate.values.fold(ActivitySummary(0, 0, 0)) { total, day ->
        ActivitySummary(
            edits = total.edits + day.privateEdits + day.publicEdits,
            created = total.created + day.created,
            published = total.published + day.published,
        )
    }
    val heatmap = countersByDate.mapValues { (_, day) -> day.privateEdits + day.publicEdits }
    val firstTrendEpochDay = through.toEpochDays() - (TREND_DAYS - 1)
    val trend = List(TREND_DAYS) { index ->
        val date = LocalDate.fromEpochDays(firstTrendEpochDay + index)
        val day = countersByDate[date]
        ActivityTrendPoint(
            date = date,
            created = day?.created ?: 0,
            published = day?.published ?: 0,
        )
    }
    return ActivityUiData(summary = summary, heatmap = heatmap, trend = trend)
}

@Composable
@OptIn(ExperimentalTime::class)
fun ActivityScreen(
    activity: PrivateActivityDto,
    modifier: Modifier = Modifier,
) {
    val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
    val uiData = remember(activity, today) { mapPrivateActivity(activity, today) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Activity", style = MaterialTheme.typography.headlineLarge)
        Text(
            "Your private rhythm stays yours. Public profiles only receive public edits and publications.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MetricCard("Edits", uiData.summary.edits.toString(), Modifier.weight(1f))
            MetricCard("Created", uiData.summary.created.toString(), Modifier.weight(1f))
            MetricCard("Published", uiData.summary.published.toString(), Modifier.weight(1f))
        }
        GlassSurface(
            modifier = Modifier.fillMaxWidth(),
            padding = PaddingValues(20.dp),
            radius = 22.dp,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Writing heatmap", style = MaterialTheme.typography.titleLarge)
                Text(
                    "A compact annual view of your private and public edits.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ContributionHeatmap(
                    activityByDate = uiData.heatmap,
                    currentMonth = YearMonth(today.year, today.month),
                    modifier = Modifier.fillMaxWidth().height(146.dp),
                )
            }
        }
        GlassSurface(
            modifier = Modifier.fillMaxWidth(),
            padding = PaddingValues(20.dp),
            radius = 22.dp,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Last 30 days", style = MaterialTheme.typography.titleLarge)
                ActivityTrendChart(uiData.trend, Modifier.fillMaxWidth().height(150.dp))
            }
        }
    }
}

@Composable
private fun MetricCard(label: String, value: String, modifier: Modifier) {
    GlassSurface(modifier, padding = PaddingValues(18.dp), radius = 18.dp) {
        Column {
            Text(value, style = MaterialTheme.typography.headlineMedium)
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ContributionHeatmap(
    activityByDate: Map<LocalDate, Int>,
    currentMonth: YearMonth,
    modifier: Modifier,
) {
    val startMonth = remember(currentMonth) { currentMonth.minusMonths(11) }
    val state = rememberHeatMapCalendarState(
        startMonth = startMonth,
        endMonth = currentMonth,
        firstVisibleMonth = startMonth,
    )
    val empty = MaterialTheme.colorScheme.surfaceVariant
    val active = MaterialTheme.colorScheme.primary
    HeatMapCalendar(
        modifier = modifier,
        state = state,
        dayContent = { day, _ ->
            val intensity = heatLevel(activityByDate[day.date] ?: 0)
            Box(
                Modifier
                    .padding(1.dp)
                    .size(12.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(
                        if (intensity == 0) empty else {
                            active.copy(alpha = 0.22f + intensity * 0.17f)
                        },
                    ),
            )
        },
    )
}

private fun heatLevel(activityCount: Int): Int = when (activityCount.coerceAtLeast(0)) {
    0 -> 0
    1 -> 1
    in 2..3 -> 2
    in 4..7 -> 3
    else -> 4
}

@Composable
private fun ActivityTrendChart(values: List<ActivityTrendPoint>, modifier: Modifier) {
    val createdColor = MaterialTheme.colorScheme.primary
    val publishedColor = MaterialTheme.colorScheme.tertiary
    LineChart(
        modifier = modifier,
        data = listOf(
            Line(
                label = "Created",
                values = values.map { it.created.toDouble() },
                color = SolidColor(createdColor),
                firstGradientFillColor = createdColor.copy(alpha = 0.18f),
                secondGradientFillColor = createdColor.copy(alpha = 0.01f),
            ),
            Line(
                label = "Published",
                values = values.map { it.published.toDouble() },
                color = SolidColor(publishedColor),
                firstGradientFillColor = publishedColor.copy(alpha = 0.12f),
                secondGradientFillColor = publishedColor.copy(alpha = 0.01f),
            ),
        ),
    )
}

private fun YearMonth.minusMonths(count: Int): YearMonth {
    val totalMonths = year * 12 + month.ordinal - count
    return YearMonth(totalMonths / 12, totalMonths % 12 + 1)
}

private const val TREND_DAYS = 30
