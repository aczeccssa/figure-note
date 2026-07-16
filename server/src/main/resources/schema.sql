CREATE SEQUENCE sync_version_seq AS BIGINT START WITH 1 INCREMENT BY 1;

CREATE TABLE users (
    id UUID PRIMARY KEY,
    email VARCHAR(320) NOT NULL,
    handle VARCHAR(30) NOT NULL,
    display_name VARCHAR(80) NOT NULL,
    avatar_url VARCHAR(2048),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT users_email_canonical CHECK (
        char_length(email) BETWEEN 3 AND 320
        AND email = lower(btrim(email))
    ),
    CONSTRAINT users_handle_format CHECK (
        char_length(handle) BETWEEN 3 AND 30
        AND handle = lower(handle)
        AND handle ~ '^[a-z0-9](?:[a-z0-9-]{1,28}[a-z0-9])$'
    ),
    CONSTRAINT users_display_name_length CHECK (
        char_length(display_name) BETWEEN 1 AND 80
    ),
    CONSTRAINT users_avatar_url_length CHECK (
        avatar_url IS NULL OR char_length(avatar_url) <= 2048
    )
);

CREATE UNIQUE INDEX users_email_unique ON users (email);
CREATE UNIQUE INDEX users_handle_unique ON users (lower(handle));

CREATE TABLE password_credentials (
    user_id UUID PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    password_hash TEXT NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT password_credentials_argon2id_format CHECK (
        password_hash ~
            '^[$]argon2id[$]v=19[$]m=[1-9][0-9]*,t=[1-9][0-9]*,p=[1-9][0-9]*[$][A-Za-z0-9+/]+={0,2}[$][A-Za-z0-9+/]+={0,2}$'
    )
);

CREATE TABLE external_identities (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    provider VARCHAR(32) NOT NULL,
    provider_subject VARCHAR(255) NOT NULL,
    provider_email VARCHAR(320),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT external_identities_provider_not_blank CHECK (
        char_length(provider) > 0
    ),
    CONSTRAINT external_identities_subject_not_blank CHECK (
        char_length(provider_subject) > 0
    ),
    UNIQUE (provider, provider_subject),
    UNIQUE (user_id, provider)
);

CREATE TABLE refresh_sessions (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    family_id UUID NOT NULL,
    token_hash CHAR(64) NOT NULL UNIQUE,
    replacement_token_hash CHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ NOT NULL,
    last_used_at TIMESTAMPTZ,
    revoked_at TIMESTAMPTZ,
    user_agent VARCHAR(512),
    ip_address VARCHAR(64),
    CONSTRAINT refresh_sessions_expiry CHECK (expires_at > created_at),
    CONSTRAINT refresh_sessions_usage_time CHECK (
        last_used_at IS NULL OR last_used_at >= created_at
    ),
    CONSTRAINT refresh_sessions_revocation_time CHECK (
        revoked_at IS NULL OR revoked_at >= created_at
    ),
    CONSTRAINT refresh_sessions_hash_format CHECK (
        token_hash ~ '^[0-9a-f]{64}$'
        AND (
            replacement_token_hash IS NULL
            OR replacement_token_hash ~ '^[0-9a-f]{64}$'
        )
    ),
    CONSTRAINT refresh_sessions_replacement_differs CHECK (
        replacement_token_hash IS NULL OR replacement_token_hash <> token_hash
    ),
    CONSTRAINT refresh_sessions_replacement_is_revoked CHECK (
        replacement_token_hash IS NULL OR revoked_at IS NOT NULL
    ),
    CONSTRAINT refresh_sessions_owner_family_token UNIQUE (
        user_id,
        family_id,
        token_hash
    ),
    CONSTRAINT refresh_sessions_replacement_family_fk FOREIGN KEY (
        user_id,
        family_id,
        replacement_token_hash
    ) REFERENCES refresh_sessions (user_id, family_id, token_hash)
        DEFERRABLE INITIALLY DEFERRED
);

CREATE INDEX refresh_sessions_user_id_idx ON refresh_sessions (user_id);
CREATE INDEX refresh_sessions_family_id_idx ON refresh_sessions (family_id);
CREATE UNIQUE INDEX refresh_sessions_replacement_predecessor_unique
    ON refresh_sessions (replacement_token_hash)
    WHERE replacement_token_hash IS NOT NULL;

CREATE FUNCTION enforce_refresh_session_chain()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    -- Keep locking separate so READ COMMITTED validation sees a prior holder's commit.
    PERFORM pg_advisory_xact_lock(
        hashtextextended(
            'refresh_sessions:' || NEW.user_id::text || ':' || NEW.family_id::text,
            0
        )
    );

    IF EXISTS (
        WITH RECURSIVE walk (
            token_hash,
            replacement_token_hash,
            path,
            has_cycle
        ) AS (
            SELECT
                session.token_hash,
                session.replacement_token_hash,
                ARRAY[session.token_hash::text],
                false
            FROM refresh_sessions AS session
            WHERE session.user_id = NEW.user_id
              AND session.family_id = NEW.family_id

            UNION ALL

            SELECT
                replacement.token_hash,
                replacement.replacement_token_hash,
                array_append(walk.path, replacement.token_hash::text),
                replacement.token_hash::text = ANY (walk.path)
            FROM walk
            JOIN refresh_sessions AS replacement
              ON replacement.user_id = NEW.user_id
             AND replacement.family_id = NEW.family_id
             AND replacement.token_hash = walk.replacement_token_hash
            WHERE NOT walk.has_cycle
        )
        SELECT 1 FROM walk WHERE has_cycle
    ) THEN
        RAISE EXCEPTION 'Refresh session replacement chain cannot contain a cycle'
            USING ERRCODE = '23514',
                  CONSTRAINT = 'refresh_sessions_replacement_cycle';
    END IF;

    IF EXISTS (
        SELECT 1
        FROM refresh_sessions AS predecessor
        JOIN refresh_sessions AS replacement
          ON replacement.user_id = predecessor.user_id
         AND replacement.family_id = predecessor.family_id
         AND replacement.token_hash = predecessor.replacement_token_hash
        WHERE predecessor.user_id = NEW.user_id
          AND predecessor.family_id = NEW.family_id
          AND predecessor.replacement_token_hash IS NOT NULL
          AND replacement.created_at <= predecessor.created_at
    ) THEN
        RAISE EXCEPTION 'Replacement refresh session must be strictly newer than its predecessor'
            USING ERRCODE = '23514',
                  CONSTRAINT = 'refresh_sessions_replacement_newer';
    END IF;

    IF (
        SELECT count(*) > 0
            AND count(*) FILTER (
                WHERE session.replacement_token_hash IS NULL
            ) <> 1
        FROM refresh_sessions AS session
        WHERE session.user_id = NEW.user_id
          AND session.family_id = NEW.family_id
    ) THEN
        RAISE EXCEPTION 'Refresh session family must form one connected replacement chain'
            USING ERRCODE = '23514',
                  CONSTRAINT = 'refresh_sessions_family_single_chain';
    END IF;

    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER refresh_sessions_chain_constraint
AFTER INSERT OR UPDATE ON refresh_sessions
DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW
EXECUTE FUNCTION enforce_refresh_session_chain();

CREATE TABLE oauth_transactions (
    id UUID PRIMARY KEY,
    state_hash CHAR(64) NOT NULL UNIQUE,
    nonce VARCHAR(255) NOT NULL,
    code_verifier VARCHAR(128) NOT NULL,
    completion_challenge VARCHAR(255) NOT NULL,
    return_uri VARCHAR(2048) NOT NULL,
    link_user_id UUID REFERENCES users (id) ON DELETE CASCADE,
    completion_code_hash CHAR(64) UNIQUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    CONSTRAINT oauth_transactions_expiry CHECK (expires_at > created_at),
    CONSTRAINT oauth_transactions_nonce_not_blank CHECK (char_length(nonce) > 0),
    CONSTRAINT oauth_transactions_verifier_format CHECK (
        char_length(code_verifier) BETWEEN 43 AND 128
        AND code_verifier ~ '^[A-Za-z0-9._~-]+$'
    ),
    CONSTRAINT oauth_transactions_challenge_not_blank CHECK (
        char_length(completion_challenge) > 0
    ),
    CONSTRAINT oauth_transactions_return_uri_not_blank CHECK (
        char_length(return_uri) > 0
    ),
    CONSTRAINT oauth_transactions_hash_format CHECK (
        state_hash ~ '^[0-9a-f]{64}$'
        AND (
            completion_code_hash IS NULL
            OR completion_code_hash ~ '^[0-9a-f]{64}$'
        )
    ),
    CONSTRAINT oauth_transactions_completion_state CHECK (
        (completion_code_hash IS NULL AND completed_at IS NULL)
        OR (completion_code_hash IS NOT NULL AND completed_at IS NOT NULL)
    ),
    CONSTRAINT oauth_transactions_completion_time CHECK (
        completed_at IS NULL OR completed_at >= created_at
    )
);

CREATE INDEX oauth_transactions_expires_at_idx ON oauth_transactions (expires_at);

CREATE TABLE notes (
    id UUID PRIMARY KEY,
    owner_id UUID NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    title VARCHAR(160) NOT NULL DEFAULT '',
    markdown TEXT NOT NULL DEFAULT '',
    content_fingerprint CHAR(64) NOT NULL,
    visibility VARCHAR(7) NOT NULL DEFAULT 'PRIVATE',
    revision BIGINT NOT NULL DEFAULT 0,
    sync_version BIGINT NOT NULL DEFAULT nextval('sync_version_seq'),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at TIMESTAMPTZ,
    deleted_at TIMESTAMPTZ,
    CONSTRAINT notes_owner_identity UNIQUE (id, owner_id),
    CONSTRAINT notes_title_length CHECK (char_length(title) <= 160),
    CONSTRAINT notes_markdown_size CHECK (
        octet_length(convert_to(markdown, 'UTF8')) <= 524288
    ),
    CONSTRAINT notes_content_fingerprint_format CHECK (
        content_fingerprint ~ '^[0-9a-f]{64}$'
    ),
    CONSTRAINT notes_visibility CHECK (visibility IN ('PRIVATE', 'PUBLIC')),
    CONSTRAINT notes_revision_non_negative CHECK (revision >= 0),
    CONSTRAINT notes_sync_version_positive CHECK (sync_version > 0),
    CONSTRAINT notes_publication_time CHECK (
        visibility = 'PRIVATE' OR published_at IS NOT NULL
    )
);

CREATE INDEX notes_owner_sync_version_idx ON notes (owner_id, sync_version);
CREATE INDEX notes_owner_updated_at_idx ON notes (owner_id, updated_at DESC, id);
CREATE INDEX notes_public_feed_idx
    ON notes (published_at DESC, id DESC)
    WHERE visibility = 'PUBLIC' AND deleted_at IS NULL;
CREATE INDEX notes_public_author_idx
    ON notes (owner_id, published_at DESC, id DESC)
    WHERE visibility = 'PUBLIC' AND deleted_at IS NULL;

CREATE TABLE tags (
    id UUID PRIMARY KEY,
    owner_id UUID NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    name VARCHAR(32) NOT NULL,
    normalized_name VARCHAR(32) NOT NULL,
    revision BIGINT NOT NULL DEFAULT 0,
    sync_version BIGINT NOT NULL DEFAULT nextval('sync_version_seq'),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ,
    CONSTRAINT tags_owner_identity UNIQUE (id, owner_id),
    CONSTRAINT tags_name_canonical CHECK (
        char_length(name) BETWEEN 1 AND 32
        AND name = btrim(name)
    ),
    CONSTRAINT tags_normalized_name_matches_name CHECK (
        normalized_name = lower(btrim(name))
    ),
    CONSTRAINT tags_revision_non_negative CHECK (revision >= 0),
    CONSTRAINT tags_sync_version_positive CHECK (sync_version > 0)
);

CREATE UNIQUE INDEX tags_owner_normalized_name_unique
    ON tags (owner_id, normalized_name)
    WHERE deleted_at IS NULL;
CREATE INDEX tags_owner_sync_version_idx ON tags (owner_id, sync_version);

CREATE TABLE note_tags (
    owner_id UUID NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    note_id UUID NOT NULL,
    tag_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (note_id, tag_id),
    FOREIGN KEY (note_id, owner_id)
        REFERENCES notes (id, owner_id)
        ON DELETE CASCADE,
    FOREIGN KEY (tag_id, owner_id)
        REFERENCES tags (id, owner_id)
        ON DELETE CASCADE
);

CREATE INDEX note_tags_owner_tag_idx ON note_tags (owner_id, tag_id, note_id);

CREATE FUNCTION enforce_note_tag_limit()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    IF TG_OP = 'UPDATE'
        AND NEW.owner_id = OLD.owner_id
        AND NEW.note_id = OLD.note_id THEN
        RETURN NEW;
    END IF;

    PERFORM 1
    FROM notes
    WHERE id = NEW.note_id AND owner_id = NEW.owner_id
    FOR UPDATE;

    IF (
        SELECT count(*)
        FROM note_tags
        WHERE owner_id = NEW.owner_id AND note_id = NEW.note_id
    ) >= 20 THEN
        RAISE EXCEPTION 'A note cannot have more than 20 tags'
            USING ERRCODE = '23514', CONSTRAINT = 'note_tags_max_20';
    END IF;

    RETURN NEW;
END;
$$;

CREATE TRIGGER note_tags_max_20_trigger
BEFORE INSERT OR UPDATE OF owner_id, note_id ON note_tags
FOR EACH ROW
EXECUTE FUNCTION enforce_note_tag_limit();

CREATE TABLE processed_operations (
    owner_id UUID NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    operation_id UUID NOT NULL,
    response_json JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (owner_id, operation_id)
);

CREATE INDEX processed_operations_created_at_idx
    ON processed_operations (created_at);

CREATE TABLE note_activity_daily (
    owner_id UUID NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    activity_date DATE NOT NULL,
    private_edit_count INTEGER NOT NULL DEFAULT 0,
    public_edit_count INTEGER NOT NULL DEFAULT 0,
    created_count INTEGER NOT NULL DEFAULT 0,
    published_count INTEGER NOT NULL DEFAULT 0,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (owner_id, activity_date),
    CONSTRAINT note_activity_daily_counts_non_negative CHECK (
        private_edit_count >= 0
        AND public_edit_count >= 0
        AND created_count >= 0
        AND published_count >= 0
    )
);
