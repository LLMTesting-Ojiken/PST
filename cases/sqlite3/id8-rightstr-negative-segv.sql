-- Bug 8 (SQLite): SIGSEGV in the bundled rightstr() when the length argument is
-- a large negative number.
-- Component: C6 (Structural Amplification). Type: crash. Status: fixed upstream.
-- A negative length is turned into a length of len - n, so the copy reads and
-- writes past the allocated buffer.
SELECT rightstr('abcdef', -1);
-- Observed: the process dies with SIGSEGV (exit 134) on the affected build;
-- an intermediate build of the same version returns SQLITE_NOMEM instead, see
-- id20-rightstr-negative-nomem.sql.
