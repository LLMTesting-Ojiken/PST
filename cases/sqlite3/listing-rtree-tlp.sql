-- Listing 5 (paper): an R-tree coordinate constraint coerces a TEXT bound to a
-- number, so the three TLP partitions no longer cover the one-row table.
-- Component: the R-tree extension, C6 (Structural Amplification).
CREATE VIRTUAL TABLE r USING rtree(i,l,h);
INSERT INTO r(h) VALUES ('abc');
SELECT COUNT(*) FROM r;
-- 1
SELECT COUNT(*) FROM r WHERE h BETWEEN 'x' AND 'z';
-- Expected 0 (the row does not satisfy the predicate on its own value)
-- Observed 1 (3.30.1); 0 from 3.54.1
SELECT COUNT(*) FROM r WHERE NOT (h BETWEEN 'x' AND 'z');
-- 1
SELECT COUNT(*) FROM r WHERE (h BETWEEN 'x' AND 'z') IS NULL;
-- Expected 0; observed 0
-- Partition sum: expected 1, 0, 1, 0 -- observed 1, 1, 1, 0 (two partitions claim
-- the same row, so the sum exceeds the table size).
