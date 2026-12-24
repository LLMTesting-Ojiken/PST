-- Bug 4 (SQLite): the two-argument form of substr() at INT64_MIN drops the last
-- character.
-- Component: C5 (Argument Rewriting). Status: fixed upstream.
-- The two-argument form takes every character from the start position to the
-- end of the string, so the result must be the whole string.
SELECT substr('abcdefghi', -9223372036854775808);
-- Expected: abcdefghi
-- Observed on 3.54.1: abcdefghi (after the fix); the report recorded a
-- length-1 character count before the fix.
