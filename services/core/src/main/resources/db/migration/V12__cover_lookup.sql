-- Works that TMDB or IGDB can have a picture of, with the id that they have there. A worker asks for the address of the
-- picture and writes it into core.media, with the name of the service as cover_source.
CREATE TABLE core.cover_lookup (
    media_id    uuid PRIMARY KEY REFERENCES core.media (id) ON DELETE CASCADE,
    service     text NOT NULL,
    external_id text NOT NULL,
    -- From when on the service may be asked, for the first time or again.
    due_at      timestamptz NOT NULL DEFAULT now(),
    -- When the service last gave the picture that the work has. NULL without one. We may keep it for only 6 months.
    received_at timestamptz
);

CREATE INDEX cover_lookup_due_at_idx ON core.cover_lookup (service, due_at);
CREATE INDEX cover_lookup_received_at_idx ON core.cover_lookup (service, received_at) WHERE received_at IS NOT NULL;

-- One row for each service, so that all workers together ask it one after the other and wait when it wants a pause.
CREATE TABLE core.cover_service (
    service text PRIMARY KEY,
    free_at timestamptz NOT NULL
);
