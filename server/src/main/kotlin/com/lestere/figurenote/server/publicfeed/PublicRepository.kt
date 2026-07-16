package com.lestere.figurenote.server.publicfeed

import com.lestere.figurenote.contract.common.ContractJson
import com.lestere.figurenote.contract.publicfeed.PublicAuthorDto
import com.lestere.figurenote.contract.publicfeed.PublicFeedItemDto
import com.lestere.figurenote.contract.publicfeed.PublicNoteDto
import com.lestere.figurenote.server.notes.awaitResult
import io.smallrye.mutiny.Uni
import io.vertx.kotlin.coroutines.vertxFuture
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.util.UUID
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import org.hibernate.reactive.mutiny.Mutiny

class HibernatePublicRepository(
    private val sessionFactory: Mutiny.SessionFactory,
) : PublicRepository {
    override suspend fun feed(
        after: PublicFeedCursor?,
        limit: Int,
        normalizedTag: String?,
        authorHandle: String?,
    ): List<PublicFeedItemDto> = sessionFactory.withSession { session ->
        suspendAsUni {
            val sql = buildString {
                append(PUBLIC_FEED_SQL)
                if (authorHandle != null) append(" and u.handle = :authorHandle")
                if (normalizedTag != null) append(PUBLIC_TAG_FILTER_SQL)
                if (after != null) append(PUBLIC_CURSOR_FILTER_SQL)
                append(PUBLIC_FEED_GROUP_AND_ORDER_SQL)
            }
            val query = session.createNativeQuery<Array<Any>>(sql)
                .setParameter("limit", limit)
            if (authorHandle != null) query.setParameter("authorHandle", authorHandle)
            if (normalizedTag != null) query.setParameter("normalizedTag", normalizedTag)
            if (after != null) {
                query.setParameter("cursorPublishedAt", after.publishedAt)
                query.setParameter("cursorNoteId", after.noteId)
            }
            query.getResultList().awaitResult().map(::feedItem)
        }
    }.awaitResult()

    override suspend fun note(noteId: UUID): PublicNoteDto? =
        sessionFactory.withSession { session ->
            suspendAsUni {
                session.createNativeQuery<Array<Any>>(PUBLIC_DETAIL_SQL)
                    .setParameter("noteId", noteId)
                    .getSingleResultOrNull()
                    .awaitResult()
                    ?.let(::publicNote)
            }
        }.awaitResult()

    override suspend fun author(handle: String): PublicAuthorDto? =
        sessionFactory.withSession { session ->
            suspendAsUni {
                session.createNativeQuery<Array<Any>>(PUBLIC_AUTHOR_SQL)
                    .setParameter("handle", handle)
                    .getSingleResultOrNull()
                    .awaitResult()
                    ?.let(::publicAuthor)
            }
        }.awaitResult()

    private fun feedItem(row: Array<Any>): PublicFeedItemDto = PublicFeedItemDto(
        noteId = row[0].toString(),
        authorHandle = row[1].toString(),
        authorDisplayName = row[2].toString(),
        title = row[3].toString(),
        excerpt = row[4].toString(),
        tags = decodeTags(row[5]),
        publishedAt = row[6].asInstant().toString(),
    )

    private fun publicNote(row: Array<Any>): PublicNoteDto = PublicNoteDto(
        id = row[0].toString(),
        author = PublicAuthorDto(
            handle = row[1].toString(),
            displayName = row[2].toString(),
            avatarUrl = row[3] as String?,
        ),
        title = row[4].toString(),
        markdown = row[5].toString(),
        tags = decodeTags(row[6]),
        publishedAt = row[7].asInstant().toString(),
        updatedAt = row[8].asInstant().toString(),
    )

    private fun publicAuthor(row: Array<Any>): PublicAuthorDto = PublicAuthorDto(
        handle = row[0].toString(),
        displayName = row[1].toString(),
        avatarUrl = row[2] as String?,
    )

    private fun decodeTags(value: Any): List<String> = ContractJson.decodeFromString(
        ListSerializer(String.serializer()),
        value.toString(),
    )

    internal companion object {
        const val PUBLIC_FEED_SQL = """
            select
                n.id::text,
                u.handle,
                u.display_name,
                n.title,
                left(n.markdown, 280),
                coalesce(
                    jsonb_agg(to_jsonb(t.name) order by t.normalized_name)
                        filter (where t.id is not null),
                    '[]'::jsonb
                )::text,
                n.published_at
            from notes n
            join users u on u.id = n.owner_id
            left join note_tags nt on nt.owner_id = n.owner_id and nt.note_id = n.id
            left join tags t on t.owner_id = nt.owner_id and t.id = nt.tag_id and t.deleted_at is null
            where n.visibility = 'PUBLIC'
              and n.deleted_at is null
        """
        const val PUBLIC_TAG_FILTER_SQL = """
              and exists (
                  select 1
                  from note_tags filter_nt
                  join tags filter_t
                    on filter_t.id = filter_nt.tag_id
                   and filter_t.owner_id = filter_nt.owner_id
                  where filter_nt.owner_id = n.owner_id
                    and filter_nt.note_id = n.id
                    and filter_t.normalized_name = :normalizedTag
                    and filter_t.deleted_at is null
              )
        """
        const val PUBLIC_CURSOR_FILTER_SQL = """
              and (
                  n.published_at < :cursorPublishedAt
                  or (n.published_at = :cursorPublishedAt and n.id < :cursorNoteId)
              )
        """
        const val PUBLIC_FEED_GROUP_AND_ORDER_SQL = """
            group by n.id, u.id
            order by n.published_at desc, n.id desc
            limit :limit
        """
        const val PUBLIC_DETAIL_SQL = """
            select
                n.id::text,
                u.handle,
                u.display_name,
                u.avatar_url,
                n.title,
                n.markdown,
                coalesce(
                    jsonb_agg(to_jsonb(t.name) order by t.normalized_name)
                        filter (where t.id is not null),
                    '[]'::jsonb
                )::text,
                n.published_at,
                n.updated_at
            from notes n
            join users u on u.id = n.owner_id
            left join note_tags nt on nt.owner_id = n.owner_id and nt.note_id = n.id
            left join tags t on t.owner_id = nt.owner_id and t.id = nt.tag_id and t.deleted_at is null
            where n.id = :noteId
              and n.visibility = 'PUBLIC'
              and n.deleted_at is null
            group by n.id, u.id
        """
        const val PUBLIC_AUTHOR_SQL = """
            select author.handle, author.display_name, author.avatar_url
            from users author
            where author.handle = :handle
              and exists (
                  select 1
                  from notes public_note
                  where public_note.owner_id = author.id
                    and public_note.visibility = 'PUBLIC'
                    and public_note.deleted_at is null
              )
        """
    }
}

private fun Any.asInstant(): Instant = when (this) {
    is Instant -> this
    is OffsetDateTime -> toInstant()
    is ZonedDateTime -> toInstant()
    else -> runCatching { Instant.parse(toString()) }
        .getOrElse { OffsetDateTime.parse(toString().replace(' ', 'T')).toInstant() }
}

private fun <T> suspendAsUni(block: suspend () -> T): Uni<T> =
    Uni.createFrom().completionStage(vertxFuture { block() }.toCompletionStage())
