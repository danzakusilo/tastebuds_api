-- For the second look at a match, which counts what the texts on the favourites say. NULL in a match without texts.
ALTER TABLE core.quick_match
    -- In the order of the request, because the first one has the first turn.
    ADD COLUMN favourites      uuid[],
    -- The takes whose texts may be read for this match. Only these have been counted towards the limits.
    ADD COLUMN texts           uuid[],
    -- The secret that chooses among too many people, so that the second look asks the same ones as the first.
    ADD COLUMN lot             bytea,
    -- When the client stops waiting. A match that is still REFINING after this counts as SKIPPED, and stays that way.
    ADD COLUMN refine_until    timestamptz,
    -- Next to the first picks and not in place of them, because they are deleted with the texts.
    ADD COLUMN refined_picks   jsonb,
    ADD COLUMN refined_version text;

-- Takes back what a text has changed when the text is deleted or replaced. A trigger, so that it happens in the same transaction
-- and no way to delete a take can forget it. A worker that is refining the match at this moment then can't save its picks.
CREATE FUNCTION core.forget_refined_matches() RETURNS trigger
    LANGUAGE plpgsql AS
$$
DECLARE
    forgotten uuid[];
    matches   uuid[];
BEGIN
    IF TG_OP = 'DELETE' THEN
        SELECT array_agg(id) INTO forgotten FROM old_takes WHERE text IS NOT NULL;
    ELSE
        SELECT array_agg(o.id) INTO forgotten
        FROM old_takes o JOIN new_takes n ON n.id = o.id
        WHERE o.text IS NOT NULL AND n.text IS DISTINCT FROM o.text;
    END IF;
    IF forgotten IS NULL THEN
        RETURN NULL;
    END IF;
    SELECT array_agg(match.id) INTO matches
    FROM old_takes take JOIN core.quick_match match ON match.owner_id = take.owner_id AND take.id = ANY (match.texts)
    WHERE take.id = ANY (forgotten) AND match.status IN ('REFINING', 'REFINED');
    -- Always in the same order, so that two of these never wait for each other.
    PERFORM FROM core.quick_match WHERE id = ANY (matches) ORDER BY id FOR UPDATE;
    UPDATE core.quick_match SET status = 'SKIPPED', refined_picks = NULL, refined_version = NULL WHERE id = ANY (matches);
    RETURN NULL;
END
$$;

CREATE TRIGGER forget_refined_matches_on_delete
    AFTER DELETE ON core.take REFERENCING OLD TABLE AS old_takes
    FOR EACH STATEMENT EXECUTE FUNCTION core.forget_refined_matches();
CREATE TRIGGER forget_refined_matches_on_update
    AFTER UPDATE ON core.take REFERENCING OLD TABLE AS old_takes NEW TABLE AS new_takes
    FOR EACH STATEMENT EXECUTE FUNCTION core.forget_refined_matches();
