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
    -- 0 (nobody knows it) to 100 (everybody does), the highest of its entries.
    popularity    integer NOT NULL,
    -- The title in the form that searches are compared with: lower case, without accents and punctuation.
    search_title  text NOT NULL,
    -- Every known title in that form, each between bars: `| dune | dune part one |`.
    search_titles text NOT NULL,
    -- search_titles plus the creators and the year.
    search_text   text NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX media_search_text_idx ON core.media USING gin (search_text public.gin_trgm_ops);
-- A search for a common word stops after the best known matches.
CREATE INDEX media_popularity_idx ON core.media (popularity DESC, id);
CREATE INDEX media_details_idx ON core.media (search_title, kind, year);

-- What one source says about a work, under the id that this source gives it.
CREATE TABLE core.media_entry (
    source      text NOT NULL,
    external_id text NOT NULL,
    media_id    uuid NOT NULL REFERENCES core.media (id),
    -- True for the entry that the title, kind and creators of the work come from.
    describes   boolean NOT NULL,
    -- All titles in this entry, in the form of media.search_title.
    titles      text[] NOT NULL,
    popularity  integer NOT NULL,
    PRIMARY KEY (source, external_id)
);

CREATE INDEX media_entry_media_id_idx ON core.media_entry (media_id);

-- Ids that a work has in other sources, as far as its own sources say. That can be wrong, and two works can have the same.
CREATE TABLE core.media_mention (
    source      text NOT NULL,
    external_id text NOT NULL,
    media_id    uuid NOT NULL REFERENCES core.media (id),
    PRIMARY KEY (source, external_id, media_id)
);

CREATE INDEX media_mention_media_id_idx ON core.media_mention (media_id);

-- Which searches a source has answered for which kinds, so that it isn't asked again for a day. The search itself is kept
-- only as a hash.
CREATE TABLE core.answered_search (
    search_hash uuid NOT NULL,
    source      text NOT NULL,
    kinds       text[] NOT NULL,
    -- True when the source had more than it sent. Then this says nothing about a search for only some of the kinds.
    is_cut_off  boolean NOT NULL,
    answered_at timestamptz NOT NULL,
    PRIMARY KEY (search_hash, source, kinds)
);

CREATE INDEX answered_search_answered_at_idx ON core.answered_search (answered_at);
