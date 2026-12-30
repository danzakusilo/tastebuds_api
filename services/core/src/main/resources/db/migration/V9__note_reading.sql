-- What the language model understood of the texts that people wrote. The same text about the same work is read once, for
-- everybody who wrote it.
CREATE TABLE core.note_reading (
    -- SHA-256 of the rubric version, the work and the text.
    note_hash  bytea PRIMARY KEY,
    -- The version of vibes/rubric.md that it was read with.
    rubric     text NOT NULL,
    -- The row in llm_call. Only the worker that made this call may save the answer.
    call_id    uuid NOT NULL,
    started_at timestamptz NOT NULL,
    is_done    boolean NOT NULL,
    -- One value from -1 to 1 for each axis, in the order of VibeAxis, and how sure each one is, from 0 to 1. NULL while the
    -- text is being read, and when the model had no usable answer to it.
    feel       real[],
    sureness   real[]
);

-- Whose text it is. A reading is deleted with the last take that has it.
CREATE TABLE core.take_reading (
    -- Checked at the end of the transaction, because the trigger below needs these rows after the take is gone.
    take_id   uuid NOT NULL REFERENCES core.take (id) DEFERRABLE INITIALLY DEFERRED,
    note_hash bytea NOT NULL REFERENCES core.note_reading (note_hash) ON DELETE CASCADE,
    PRIMARY KEY (take_id, note_hash)
);

CREATE INDEX take_reading_note_hash_idx ON core.take_reading (note_hash);

-- Deletes what was computed from a text together with the text. A trigger, so that it happens in the same transaction and no
-- way to delete a take can forget it. A worker that is reading the text at this moment finds no row to save its answer in.
CREATE FUNCTION core.forget_note_readings() RETURNS trigger
    LANGUAGE plpgsql AS
$$
DECLARE
    forgotten uuid[];
    hashes    bytea[];
BEGIN
    IF TG_OP = 'DELETE' THEN
        SELECT array_agg(id) INTO forgotten FROM old_takes WHERE text IS NOT NULL;
    ELSE
        SELECT array_agg(o.id) INTO forgotten
        FROM old_takes o JOIN new_takes n ON n.id = o.id
        WHERE o.text IS NOT NULL AND n.text IS DISTINCT FROM o.text;
    END IF;
    SELECT array_agg(DISTINCT note_hash) INTO hashes FROM core.take_reading WHERE take_id = ANY (forgotten);
    IF hashes IS NULL THEN
        RETURN NULL;
    END IF;
    -- When the last two takes with a text are deleted at the same moment, the second one waits here and then sees that the
    -- first one is gone. Always in the same order, so that two of these never wait for each other.
    PERFORM FROM core.note_reading WHERE note_hash = ANY (hashes) ORDER BY note_hash FOR UPDATE;
    DELETE FROM core.take_reading WHERE take_id = ANY (forgotten);
    DELETE FROM core.note_reading reading
    WHERE note_hash = ANY (hashes)
      AND NOT EXISTS (SELECT FROM core.take_reading other WHERE other.note_hash = reading.note_hash);
    RETURN NULL;
END
$$;

CREATE TRIGGER forget_note_readings_on_delete
    AFTER DELETE ON core.take REFERENCING OLD TABLE AS old_takes
    FOR EACH STATEMENT EXECUTE FUNCTION core.forget_note_readings();
CREATE TRIGGER forget_note_readings_on_update
    AFTER UPDATE ON core.take REFERENCING OLD TABLE AS old_takes NEW TABLE AS new_takes
    FOR EACH STATEMENT EXECUTE FUNCTION core.forget_note_readings();
