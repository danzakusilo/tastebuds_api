-- pg_trgm is a trusted extension: the database owner (`migrator`) may create it, unlike pgvector in V1.
CREATE EXTENSION IF NOT EXISTS pg_trgm WITH SCHEMA public;

CREATE TABLE core.media (
    id            uuid PRIMARY KEY,
    kind          text NOT NULL,
    title         text NOT NULL,
    year          integer,
    creators      text[] NOT NULL,
    description   text,
    tags          text[] NOT NULL,
    cover_url     text,
    -- 0 (nobody knows it) to 100 (everybody does), estimated by the source.
    popularity    integer NOT NULL,
    -- Every known title in its search form, each between bars and the shown one first: `| dune | dune part one |`.
    search_titles text NOT NULL,
    -- search_titles plus the creators and the year.
    search_text   text NOT NULL,
    -- Set when two rows turn out to be the same work. The row stays, so that an id that somebody holds keeps its meaning.
    merged_into   uuid REFERENCES core.media (id),
    created_at    timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX media_search_text_idx ON core.media USING gin (search_text public.gin_trgm_ops);

CREATE TABLE core.media_external_id (
    source      text NOT NULL,
    external_id text NOT NULL,
    media_id    uuid NOT NULL REFERENCES core.media (id),
    PRIMARY KEY (source, external_id)
);

CREATE INDEX media_external_id_media_id_idx ON core.media_external_id (media_id);

-- Which searches a source has answered, so that it isn't asked again for a day. The search itself is kept only as a hash.
CREATE TABLE core.answered_search (
    search_hash uuid NOT NULL,
    source      text NOT NULL,
    answered_at timestamptz NOT NULL,
    PRIMARY KEY (search_hash, source)
);

CREATE INDEX answered_search_answered_at_idx ON core.answered_search (answered_at);
