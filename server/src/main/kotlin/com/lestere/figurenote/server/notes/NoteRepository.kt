package com.lestere.figurenote.server.notes

import com.lestere.figurenote.server.activity.ActivityDelta
import com.lestere.figurenote.server.activity.HibernateActivityRepository
import com.lestere.figurenote.server.sync.SyncChangeBatch
import com.lestere.figurenote.server.sync.SyncOperationContext
import com.lestere.figurenote.server.sync.SyncRepository
import io.smallrye.mutiny.Uni
import io.vertx.kotlin.coroutines.vertxFuture
import java.time.Instant
import java.util.UUID
import org.hibernate.LockMode
import org.hibernate.reactive.mutiny.Mutiny

class HibernateNoteRepository(
    private val sessionFactory: Mutiny.SessionFactory,
) : SyncRepository {
    override suspend fun <T> withOperation(
        ownerId: UUID,
        operationId: UUID,
        block: suspend SyncOperationContext.() -> T,
    ): T = sessionFactory.withTransaction { session, _ ->
        suspendAsUni {
            val context = HibernateOperationContext(session, ownerId, operationId)
            context.acquireOperationLock()
            block(context)
        }
    }.awaitResult()

    override suspend fun pull(
        ownerId: UUID,
        afterSyncVersion: Long,
        limit: Int,
    ): SyncChangeBatch = sessionFactory.withSession { session ->
        suspendAsUni {
            val keys = changeKeys(session, ownerId, afterSyncVersion, limit)
            val notes = mutableListOf<NoteSnapshot>()
            val tags = mutableListOf<TagEntity>()
            for (key in keys) {
                when (key.kind) {
                    ChangeKind.NOTE -> loadNote(session, ownerId, key.id)?.let { note ->
                        notes += NoteSnapshot(note, loadNoteTagIds(session, ownerId, note.id))
                    }
                    ChangeKind.TAG -> loadTag(session, ownerId, key.id)?.let(tags::add)
                }
            }
            SyncChangeBatch(notes = notes, tags = tags)
        }
    }.awaitResult()

    private suspend fun changeKeys(
        session: Mutiny.Session,
        ownerId: UUID,
        afterSyncVersion: Long,
        limit: Int,
    ): List<ChangeKey> {
        @Suppress("UNCHECKED_CAST")
        val rows = session.createNativeQuery<Array<Any>>(PULL_CHANGE_KEYS_SQL)
            .setParameter("ownerId", ownerId)
            .setParameter("afterSyncVersion", afterSyncVersion)
            .setParameter("limit", limit)
            .getResultList()
            .awaitResult()
        return rows.map { row ->
            ChangeKey(
                kind = when (row[0].toString()) {
                    "note" -> ChangeKind.NOTE
                    "tag" -> ChangeKind.TAG
                    else -> error("Unsupported sync change kind")
                },
                id = UUID.fromString(row[1].toString()),
            )
        }
    }

    private inner class HibernateOperationContext(
        private val session: Mutiny.Session,
        override val ownerId: UUID,
        private val operationId: UUID,
    ) : SyncOperationContext {
        suspend fun acquireOperationLock() {
            acquireAdvisoryLock("operation:$ownerId:$operationId")
        }

        private suspend fun acquireAdvisoryLock(lockKey: String) {
            session.createNativeQuery(OPERATION_LOCK_SQL, Int::class.javaObjectType)
                .setParameter("lockKey", lockKey)
                .getSingleResult()
                .awaitResult()
        }

        override suspend fun replayResultJson(): String? =
            session.createNativeQuery(REPLAY_RESULT_SQL, String::class.java)
                .setParameter("ownerId", ownerId)
                .setParameter("operationId", operationId)
                .getSingleResultOrNull()
                .awaitResult()

        override suspend fun storeResultJson(responseJson: String) {
            session.createNativeQuery<Int>(STORE_RESULT_SQL)
                .setParameter("ownerId", ownerId)
                .setParameter("operationId", operationId)
                .setParameter("responseJson", responseJson)
                .executeUpdate()
                .awaitResult()
        }

        override suspend fun findNote(noteId: UUID): NoteEntity? {
            acquireAdvisoryLock("note:$ownerId:$noteId")
            return session.createSelectionQuery(OWNER_SCOPED_NOTE_HQL, NoteEntity::class.java)
                .setParameter("ownerId", ownerId)
                .setParameter("id", noteId)
                .setLockMode(LockMode.PESSIMISTIC_WRITE)
                .getSingleResultOrNull()
                .awaitResult()
        }

        override suspend fun findTag(tagId: UUID): TagEntity? {
            acquireAdvisoryLock("tag:$ownerId:$tagId")
            return session.createSelectionQuery(OWNER_SCOPED_TAG_HQL, TagEntity::class.java)
                .setParameter("ownerId", ownerId)
                .setParameter("id", tagId)
                .setLockMode(LockMode.PESSIMISTIC_WRITE)
                .getSingleResultOrNull()
                .awaitResult()
        }

        override suspend fun findActiveTagByNormalizedName(normalizedName: String): TagEntity? {
            acquireAdvisoryLock("tag-name:$ownerId:$normalizedName")
            return session.createSelectionQuery(OWNER_SCOPED_NORMALIZED_TAG_HQL, TagEntity::class.java)
                .setParameter("ownerId", ownerId)
                .setParameter("normalizedName", normalizedName)
                .setLockMode(LockMode.PESSIMISTIC_WRITE)
                .getSingleResultOrNull()
                .awaitResult()
        }

        override suspend fun findActiveTags(tagIds: Set<UUID>): List<TagEntity> {
            if (tagIds.isEmpty()) return emptyList()
            return session.createSelectionQuery(OWNER_SCOPED_ACTIVE_TAGS_HQL, TagEntity::class.java)
                .setParameter("ownerId", ownerId)
                .setParameter("ids", tagIds)
                .setLockMode(LockMode.PESSIMISTIC_WRITE)
                .getResultList()
                .awaitResult()
        }

        override suspend fun saveNote(note: NoteEntity, isNew: Boolean) {
            require(note.ownerId == ownerId) { "note owner must match authenticated owner" }
            if (isNew) {
                session.persist(note).awaitResult()
                session.flush().awaitResult()
            }
        }

        override suspend fun saveTag(tag: TagEntity, isNew: Boolean) {
            require(tag.ownerId == ownerId) { "tag owner must match authenticated owner" }
            if (isNew) {
                session.persist(tag).awaitResult()
                session.flush().awaitResult()
            }
        }

        override suspend fun noteTagIds(noteId: UUID): List<UUID> =
            loadNoteTagIds(session, ownerId, noteId)

        override suspend fun noteIdsForTag(tagId: UUID): List<UUID> =
            session.createNativeQuery(NOTE_IDS_FOR_TAG_SQL, String::class.java)
                .setParameter("ownerId", ownerId)
                .setParameter("tagId", tagId)
                .getResultList()
                .awaitResult()
                .map(UUID::fromString)

        override suspend fun replaceNoteTags(noteId: UUID, tagIds: Set<UUID>) {
            session.createNativeQuery<Int>(DELETE_NOTE_TAGS_SQL)
                .setParameter("ownerId", ownerId)
                .setParameter("noteId", noteId)
                .executeUpdate()
                .awaitResult()
            tagIds.sortedBy(UUID::toString).forEach { tagId ->
                session.createNativeQuery<Int>(INSERT_NOTE_TAG_SQL)
                    .setParameter("ownerId", ownerId)
                    .setParameter("noteId", noteId)
                    .setParameter("tagId", tagId)
                    .executeUpdate()
                    .awaitResult()
            }
        }

        override suspend fun removeTagLinks(tagId: UUID) {
            session.createNativeQuery<Int>(DELETE_TAG_LINKS_SQL)
                .setParameter("ownerId", ownerId)
                .setParameter("tagId", tagId)
                .executeUpdate()
                .awaitResult()
        }

        override suspend fun nextSyncVersion(): Long =
            session.createNativeQuery(NEXT_SYNC_VERSION_SQL, Long::class.javaObjectType)
                .getSingleResult()
                .awaitResult()

        override suspend fun recordActivity(delta: ActivityDelta, at: Instant) {
            HibernateActivityRepository.record(session, ownerId, at, delta)
        }
    }

    private data class ChangeKey(val kind: ChangeKind, val id: UUID)
    private enum class ChangeKind { NOTE, TAG }

    internal companion object {
        const val OWNER_SCOPED_NOTE_HQL =
            "from NoteEntity n where n.ownerId = :ownerId and n.id = :id"
        const val OWNER_SCOPED_TAG_HQL =
            "from TagEntity t where t.ownerId = :ownerId and t.id = :id"
        const val OWNER_SCOPED_NORMALIZED_TAG_HQL = """
            from TagEntity t
            where t.ownerId = :ownerId
              and t.normalizedName = :normalizedName
              and t.deletedAt is null
        """
        const val OWNER_SCOPED_ACTIVE_TAGS_HQL = """
            from TagEntity t
            where t.ownerId = :ownerId
              and t.id in (:ids)
              and t.deletedAt is null
        """
        const val PULL_CHANGE_KEYS_SQL = """
            select change_kind, id::text, sync_version
            from (
                select 'note' as change_kind, id, sync_version
                from notes
                where owner_id = :ownerId and sync_version > :afterSyncVersion
                union all
                select 'tag' as change_kind, id, sync_version
                from tags
                where owner_id = :ownerId and sync_version > :afterSyncVersion
            ) changes
            order by sync_version, id
            limit :limit
        """
        const val OPERATION_LOCK_SQL = """
            select 1
            from (
                select pg_advisory_xact_lock(hashtextextended(:lockKey, 0))
            ) operation_lock
        """
        const val REPLAY_RESULT_SQL = """
            select response_json::text
            from processed_operations
            where owner_id = :ownerId and operation_id = :operationId
        """
        const val STORE_RESULT_SQL = """
            insert into processed_operations (owner_id, operation_id, response_json)
            values (:ownerId, :operationId, cast(:responseJson as jsonb))
        """
        const val NEXT_SYNC_VERSION_SQL = "select nextval('sync_version_seq')"
        const val LOAD_NOTE_TAG_IDS_SQL = """
            select tag_id::text
            from note_tags
            where owner_id = :ownerId and note_id = :noteId
            order by tag_id
        """
        const val DELETE_NOTE_TAGS_SQL = """
            delete from note_tags
            where owner_id = :ownerId and note_id = :noteId
        """
        const val NOTE_IDS_FOR_TAG_SQL = """
            select note_id::text
            from note_tags
            where owner_id = :ownerId and tag_id = :tagId
            order by note_id
        """
        const val INSERT_NOTE_TAG_SQL = """
            insert into note_tags (owner_id, note_id, tag_id)
            select :ownerId, :noteId, :tagId
            where exists (
                select 1 from notes
                where id = :noteId and owner_id = :ownerId
            ) and exists (
                select 1 from tags
                where id = :tagId and owner_id = :ownerId and deleted_at is null
            )
            on conflict (note_id, tag_id) do nothing
        """
        const val DELETE_TAG_LINKS_SQL = """
            delete from note_tags
            where owner_id = :ownerId and tag_id = :tagId
        """
    }
}

private suspend fun loadNote(
    session: Mutiny.Session,
    ownerId: UUID,
    noteId: UUID,
): NoteEntity? = session.createSelectionQuery(
    HibernateNoteRepository.OWNER_SCOPED_NOTE_HQL,
    NoteEntity::class.java,
)
    .setParameter("ownerId", ownerId)
    .setParameter("id", noteId)
    .getSingleResultOrNull()
    .awaitResult()

private suspend fun loadTag(
    session: Mutiny.Session,
    ownerId: UUID,
    tagId: UUID,
): TagEntity? = session.createSelectionQuery(
    HibernateNoteRepository.OWNER_SCOPED_TAG_HQL,
    TagEntity::class.java,
)
    .setParameter("ownerId", ownerId)
    .setParameter("id", tagId)
    .getSingleResultOrNull()
    .awaitResult()

private suspend fun loadNoteTagIds(
    session: Mutiny.Session,
    ownerId: UUID,
    noteId: UUID,
): List<UUID> = session.createNativeQuery(
    HibernateNoteRepository.LOAD_NOTE_TAG_IDS_SQL,
    String::class.java,
)
    .setParameter("ownerId", ownerId)
    .setParameter("noteId", noteId)
    .getResultList()
    .awaitResult()
    .map(UUID::fromString)

private fun <T> suspendAsUni(block: suspend () -> T): Uni<T> =
    Uni.createFrom().completionStage(vertxFuture { block() }.toCompletionStage())
