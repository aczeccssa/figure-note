package com.lestere.figurenote.server.activity

import com.lestere.figurenote.contract.activity.PrivateActivityDayDto
import com.lestere.figurenote.contract.activity.PrivateActivityDto
import com.lestere.figurenote.contract.activity.PublicActivityDayDto
import com.lestere.figurenote.contract.activity.PublicActivityDto
import com.lestere.figurenote.server.notes.awaitResult
import io.smallrye.mutiny.Uni
import io.vertx.kotlin.coroutines.vertxFuture
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import org.hibernate.reactive.mutiny.Mutiny

interface ActivityRepository {
    suspend fun privateActivity(
        ownerId: UUID,
        from: LocalDate,
        through: LocalDate,
    ): PrivateActivityDto

    suspend fun publicActivity(
        handle: String,
        from: LocalDate,
        through: LocalDate,
    ): PublicActivityDto?
}

class HibernateActivityRepository(
    private val sessionFactory: Mutiny.SessionFactory,
) : ActivityRepository {
    override suspend fun privateActivity(
        ownerId: UUID,
        from: LocalDate,
        through: LocalDate,
    ): PrivateActivityDto = sessionFactory.withSession { session ->
        suspendAsUni {
            val rows = session.createNativeQuery<Array<Any?>>(PRIVATE_ACTIVITY_SQL)
                .setParameter("ownerId", ownerId)
                .setParameter("from", from)
                .setParameter("through", through)
                .getResultList()
                .awaitResult()
            PrivateActivityDto(
                rows.map { row ->
                    PrivateActivityDayDto(
                        date = row[0].toString(),
                        privateEdits = row[1].asCount(),
                        publicEdits = row[2].asCount(),
                        created = row[3].asCount(),
                        published = row[4].asCount(),
                    )
                },
            )
        }
    }.awaitResult()

    override suspend fun publicActivity(
        handle: String,
        from: LocalDate,
        through: LocalDate,
    ): PublicActivityDto? = sessionFactory.withSession { session ->
        suspendAsUni {
            val rows = session.createNativeQuery<Array<Any?>>(PUBLIC_ACTIVITY_SQL)
                .setParameter("handle", handle)
                .setParameter("from", from)
                .setParameter("through", through)
                .getResultList()
                .awaitResult()
            if (rows.isEmpty()) {
                null
            } else {
                PublicActivityDto(
                    rows.mapNotNull { row ->
                        row[0]?.let { date ->
                            PublicActivityDayDto(
                                date = date.toString(),
                                publicEdits = row[1].asCount(),
                                published = row[2].asCount(),
                            )
                        }
                    },
                )
            }
        }
    }.awaitResult()

    internal companion object {
        suspend fun record(
            session: Mutiny.Session,
            ownerId: UUID,
            at: Instant,
            delta: ActivityDelta,
        ) {
            if (delta.isEmpty) return
            session.createNativeQuery<Int>(RECORD_ACTIVITY_SQL)
                .setParameter("ownerId", ownerId)
                .setParameter("activityDate", at.atZone(ZoneOffset.UTC).toLocalDate())
                .setParameter("privateEdits", delta.privateEdits)
                .setParameter("publicEdits", delta.publicEdits)
                .setParameter("created", delta.created)
                .setParameter("published", delta.published)
                .executeUpdate()
                .awaitResult()
        }

        const val RECORD_ACTIVITY_SQL = """
            insert into note_activity_daily (
                owner_id, activity_date, private_edit_count, public_edit_count,
                created_count, published_count, updated_at
            ) values (
                :ownerId, :activityDate, :privateEdits, :publicEdits,
                :created, :published, now()
            )
            on conflict (owner_id, activity_date) do update set
                private_edit_count = note_activity_daily.private_edit_count + excluded.private_edit_count,
                public_edit_count = note_activity_daily.public_edit_count + excluded.public_edit_count,
                created_count = note_activity_daily.created_count + excluded.created_count,
                published_count = note_activity_daily.published_count + excluded.published_count,
                updated_at = now()
        """
        const val PRIVATE_ACTIVITY_SQL = """
            select
                activity_date::text,
                private_edit_count,
                public_edit_count,
                created_count,
                published_count
            from note_activity_daily
            where owner_id = :ownerId
              and activity_date between :from and :through
            order by activity_date
        """
        const val PUBLIC_ACTIVITY_SQL = """
            select
                activity.activity_date::text,
                activity.public_edit_count,
                activity.published_count
            from users author
            left join note_activity_daily activity
              on activity.owner_id = author.id
             and activity.activity_date between :from and :through
            where author.handle = :handle
              and exists (
                  select 1
                  from notes public_note
                  where public_note.owner_id = author.id
                    and public_note.visibility = 'PUBLIC'
                    and public_note.deleted_at is null
              )
            order by activity.activity_date
        """
    }
}

private fun Any?.asCount(): Int = (this as? Number)?.toInt() ?: 0

private fun <T> suspendAsUni(block: suspend () -> T): Uni<T> =
    Uni.createFrom().completionStage(vertxFuture { block() }.toCompletionStage())
