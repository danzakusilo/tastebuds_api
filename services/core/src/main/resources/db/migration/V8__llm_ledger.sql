-- What the calls to the language model cost. Nothing here says whose text it was, or which.
-- One row per month (UTC), which also knows the latest day. Adding to both in one statement, and only while they stay below their
-- limits, is what keeps parallel workers from going over.
CREATE TABLE core.llm_month (
    month       date PRIMARY KEY,
    -- In billionths of a dollar, together with the highest price of the calls that are still running.
    cost        bigint NOT NULL,
    -- The latest day (UTC) on which something was added, and what was added on it.
    day         date NOT NULL,
    cost_of_day bigint NOT NULL
);

CREATE TABLE core.llm_call (
    id            uuid PRIMARY KEY,
    month         date NOT NULL REFERENCES core.llm_month (month),
    -- The day that its cost counts for.
    day           date NOT NULL,
    called_at     timestamptz NOT NULL,
    model         text NOT NULL,
    -- A name of CallOutcome. A call stays UNFINISHED when its worker dies.
    outcome       text NOT NULL,
    -- In billionths of a dollar. The highest possible price, until the answer says what it was.
    cost          bigint NOT NULL,
    -- All input, with the part that came from the cache and cost less.
    tokens_in     integer,
    tokens_cached integer,
    tokens_out    integer,
    -- After a failure: nobody calls the model before this.
    paused_until  timestamptz
);

CREATE INDEX llm_call_called_at_idx ON core.llm_call (called_at);
CREATE INDEX llm_call_paused_until_idx ON core.llm_call (paused_until) WHERE paused_until IS NOT NULL;
