-- The picks that an anonymous session got for its favourites.
CREATE TABLE core.quick_match (
    id           uuid PRIMARY KEY,
    -- The session that asked. It identifies a person, so it never leaves the database.
    owner_id     uuid NOT NULL,
    status       text NOT NULL,
    fallback     boolean NOT NULL,
    algo_version text NOT NULL,
    -- For each pick the id of the work, the tier, the reason, the vibe words and the number of people. Never who they are.
    picks        jsonb NOT NULL,
    -- When the session ends. Nobody can reach the match after that, so the worker deletes it.
    expires_at   timestamptz NOT NULL
);

CREATE INDEX quick_match_owner_id_idx ON core.quick_match (owner_id, id);
CREATE INDEX quick_match_expires_at_idx ON core.quick_match (expires_at);

-- Who loves a work. The condition is the one of Tastes.LOVED.
CREATE INDEX take_loved_idx ON core.take (media_id, owner_id) INCLUDE (expires_at) WHERE rating >= 4;
