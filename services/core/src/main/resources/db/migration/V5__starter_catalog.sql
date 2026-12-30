-- True while the starter catalogue describes the work. Then the sources can't replace what it says.
ALTER TABLE core.media ADD COLUMN is_from_starter_catalog boolean NOT NULL DEFAULT false;

-- Which source gave the cover, as in media_entry.source.
ALTER TABLE core.media ADD COLUMN cover_source text;

-- The version of the starter catalogue (a file in the application) that was loaded last. One row at most.
CREATE TABLE core.starter_catalog (
    sha256    text PRIMARY KEY,
    loaded_at timestamptz NOT NULL DEFAULT now()
);
