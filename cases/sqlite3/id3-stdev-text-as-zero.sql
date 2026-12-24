-- Bug 3 (SQLite): stdev()/variance() count non-numeric text as 0.0 and return
-- 0.0 for empty and one-row input.
-- Component: C5 (Argument Rewriting). Status: fixed upstream.
SELECT stdev('abc');
-- Observed on 3.30.1: 0.0
-- The text argument is coerced to 0.0 and enters the accumulator as a value,
-- so a column of text yields the same statistic as a column of zeros.
