-- What someone thinks of a work. One per owner and work.
CREATE TABLE core.take (
    id              uuid PRIMARY KEY,
    -- The anonymous session that saved it. It identifies a person, so it never leaves the database.
    owner_id        uuid NOT NULL,
    media_id        uuid NOT NULL REFERENCES core.media (id),
    rating          numeric(2, 1),
    text            text,
    spoiler         boolean NOT NULL,
    logged_on       date,
    -- The key of the request that saved it last.
    idempotency_key text,
    -- When the session ends. Nobody can reach the take after that, so the worker deletes it.
    expires_at      timestamptz NOT NULL,
    UNIQUE (owner_id, media_id)
);

CREATE INDEX take_expires_at_idx ON core.take (expires_at);
