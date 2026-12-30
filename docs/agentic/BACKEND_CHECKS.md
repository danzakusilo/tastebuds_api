# What has gone wrong here before

Questions to ask of a backend change. Each one comes from a mistake that a review or an audit found in this repo; the
source is in brackets. The session goes through them while planning, the builder reads them before starting, and the
reviewer looks for them.

1. **Did you see the tool do that?** A claim about what a tool or library does (order, defaults, exit codes) is tried
   out, not remembered. [009: the order in which Helm renders files]
2. **Can a client cause it?** Look at every fallback that weakens a protection, such as letting requests through when
   Redis fails, and at every library step that handles untrusted input. Show that a client can't trigger it with load,
   parallel requests or crafted input. Network lookups and logging count too. [001: many parallel requests switched the
   rate limiter off; 004: host names in a header caused DNS lookups]
3. **Which limit ends first?** A timeout, a retry budget or a size limit usually sits inside another one, sometimes the
   default of a tool. The outer one has to be larger, and stopping the outer one has to stop the work inside. [009: Helm
   would give up before the migration does; 002 and 008: a killed migration keeps waiting for its lock]
4. **Did it fail for the right reason?** A test that expects a failure also checks which failure it was: the status, the
   error code or the message. [009: any crash counted as the expected failure]
5. **Is every part covered?** When several parts follow the same rule (the roles `api` and `worker`, all endpoints, every
   place that writes an error response), each one is tested, not only the first. [009: probes of the worker; 003: an error
   response that skipped the common format]
6. **What happens later?** For everything the change creates (a table, a key, a Job, a Secret), say what happens on
   update, on failure and on removal. [009: uninstalling leaves the Job behind]
7. **What ends up in the log?** An error message from a library can contain data of a user or a password. [008: a
   Postgres error message can contain the values of a row]

Add a question only after the same mistake has happened twice, and drop one that no longer finds anything.
