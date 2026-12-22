-- Paper listing (Section 5.3, Case 1): IFNULL correlated scalar subquery
-- duplicates rows under GROUP BY -- Structural Amplification.
-- Status: reported and FIXED upstream. Re-running this script on the engine
-- version in the paper (v26.3.0) returns the expected two rows, so the
-- duplication is no longer observable; the script is kept as the statement the
-- report was filed with.
--
-- Reported behaviour: the correlated subquery cannot change the number of
-- groups, because the correlation predicate equates the primary key, so the
-- wrapped form must agree with the in-place form. Observed instead:
--   1, 2 (2 rows)          -- in-place expression
--   1, 1, 2, 2 (4 rows)    -- correlated subquery
--
-- Run: cockroach sql --insecure < paper-ifnull-dup.sql

CREATE TABLE t (k INT PRIMARY KEY);
INSERT INTO t VALUES (1),(2);

-- Rule: IFNULL(X, c) is X if X is not NULL.
-- Instance: the expression written in place.
SELECT NULLIF(IFNULL(a.k, 0), 0) r
FROM t AS a, t GROUP BY a.k;

-- Instance: the same argument reached through a correlated scalar subquery.
SELECT NULLIF((SELECT IFNULL(x.k, 0) FROM t x WHERE x.k = a.k), 0) r
FROM t AS a, t GROUP BY a.k;
