-- Bug 10 (SQLite): abs(-0.0) preserves the negative zero sign.
-- Component: C5 (Argument Rewriting). Status: fixed upstream.
-- The sign of a zero cannot be observed through '=', so the defect only shows
-- up in the IEEE 754 representation.
SELECT abs(-0.0), abs(-0.0) = 0.0;
-- Expected: 0.0, 1
-- Observed: -0.0, 1 (3.53.x: the result keeps the sign bit)
