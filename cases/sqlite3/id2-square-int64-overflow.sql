-- Bug 2 (SQLite): square() silently wraps on 64-bit integer overflow.
-- Component: C5 (Argument Rewriting). Status: fixed upstream.
-- extension-functions.c computes x*x in 64-bit integers without an overflow
-- check, so the documented value of the call is not what comes back.
SELECT square(3037000500);
-- Expected: 9223372036854775800 (3037000500 * 3037000500)
-- Observed on 3.30.1: -9223372036709301616
