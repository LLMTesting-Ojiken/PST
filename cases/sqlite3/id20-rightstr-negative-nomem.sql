-- Bug 20 (SQLite): rightstr(s, negative) triggers a huge allocation and returns
-- SQLITE_NOMEM.
-- Component: C5 (Argument Rewriting). Status: fixed upstream.
-- Same defect as bug 8, reached on a build where the over-read is diagnosed by
-- the allocator instead of by the memory protection fault handler.
SELECT rightstr('abcdef', -1);
-- Expected: an empty result; a negative length selects no character
-- Observed on 3.30.1: SQLITE_NOMEM (A malloc() failed)
