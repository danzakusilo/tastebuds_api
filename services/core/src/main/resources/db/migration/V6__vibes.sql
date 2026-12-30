-- How a work feels, computed by the worker from what core.media says about it. Every work has a row from the start.
CREATE TABLE core.media_vibe (
    media_id   uuid PRIMARY KEY REFERENCES core.media (id) ON DELETE CASCADE,
    -- The number of the word table that it was computed with, and 0 when it still has to be computed. Two versions can't be
    -- compared, and a worker replaces only lower ones, so that an old and a new one can run at the same time.
    version    integer NOT NULL,
    -- Of that table. The same number with another checksum is another table, and has to be computed again.
    checksum   text NOT NULL DEFAULT '',
    -- One value from -1 to 1 for each axis, in the order of VibeAxis. NULL when we know too little about the work.
    feel       real[],
    -- Copies from core.media, so that a search by feel reads only this table.
    kind       text NOT NULL,
    popularity integer NOT NULL
);

CREATE INDEX media_vibe_version_idx ON core.media_vibe (version, checksum);

-- A trigger, because works are written in several places: by searches and by commands that run outside of the service. It waits
-- for a worker that is computing this very work, and then marks what that one has saved as due again.
CREATE FUNCTION core.mark_vibe_as_due() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF TG_OP = 'INSERT' THEN
        INSERT INTO core.media_vibe (media_id, version, kind, popularity) VALUES (NEW.id, 0, NEW.kind, NEW.popularity);
    ELSIF (NEW.kind, NEW.title, NEW.description, NEW.tags) IS DISTINCT FROM (OLD.kind, OLD.title, OLD.description, OLD.tags) THEN
        UPDATE core.media_vibe SET version = 0, kind = NEW.kind, popularity = NEW.popularity WHERE media_id = NEW.id;
    ELSIF NEW.popularity <> OLD.popularity THEN
        UPDATE core.media_vibe SET popularity = NEW.popularity WHERE media_id = NEW.id;
    END IF;
    RETURN NULL;
END
$$;

CREATE TRIGGER mark_vibe_as_due
    AFTER INSERT OR UPDATE OF kind, title, description, tags, popularity ON core.media
    FOR EACH ROW EXECUTE FUNCTION core.mark_vibe_as_due();

INSERT INTO core.media_vibe (media_id, version, kind, popularity) SELECT id, 0, kind, popularity FROM core.media;
