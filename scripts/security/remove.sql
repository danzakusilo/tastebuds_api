-- Everything that a scan has put in, also one that was killed. Whoever has a take on a work of the scan is a session of a scan.
DELETE FROM core.quick_match WHERE owner_id IN (
    SELECT owner_id FROM core.take
    WHERE media_id IN ('00000000-0000-4000-8000-000000000001', '00000000-0000-4000-8000-000000000002'));
DELETE FROM core.take WHERE owner_id IN (
    SELECT owner_id FROM core.take
    WHERE media_id IN ('00000000-0000-4000-8000-000000000001', '00000000-0000-4000-8000-000000000002'));
DELETE FROM core.media
WHERE id IN ('00000000-0000-4000-8000-000000000001', '00000000-0000-4000-8000-000000000002');
-- What the made-up model was asked. The takes took with them what it understood.
WITH gone AS (DELETE FROM core.llm_call WHERE model = 'scan' RETURNING month, day, cost)
UPDATE core.llm_month spent
SET cost = spent.cost - (SELECT coalesce(sum(cost), 0) FROM gone WHERE gone.month = spent.month),
    cost_of_day = spent.cost_of_day - (SELECT coalesce(sum(cost), 0) FROM gone WHERE gone.day = spent.day);
