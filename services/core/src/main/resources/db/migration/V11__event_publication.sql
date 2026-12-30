-- Spring Modulith's list of events that still have to get to Kafka, with the columns that it expects. An event is written in the
-- transaction that causes it, and its row is deleted once Kafka has it.
CREATE TABLE core.event_publication (
    id                     uuid PRIMARY KEY,
    listener_id            text NOT NULL,
    event_type             text NOT NULL,
    serialized_event       text NOT NULL,
    publication_date       timestamptz NOT NULL,
    completion_date        timestamptz,
    status                 text,
    completion_attempts    integer,
    last_resubmission_date timestamptz
);

CREATE INDEX event_publication_serialized_event_hash_idx ON core.event_publication USING hash (serialized_event);
CREATE INDEX event_publication_by_completion_date_idx ON core.event_publication (completion_date);
