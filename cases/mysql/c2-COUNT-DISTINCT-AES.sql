-- Bug 22 (MySQL): COUNT(DISTINCT ...) counts a NULL returned by AES_ENCRYPT()
-- that arrives through a scalar subquery.
-- Component: C5 (Argument Rewriting, function-argument equivalence rules).
-- Tracker: https://bugs.mysql.com/bug.php?id=121270 (Closed, fixed in 27.1.0).
--
-- Rule: AES_ENCRYPT(X,k) returns NULL when either argument is NULL, and
--       COUNT(DISTINCT ...) ignores NULL. Both calls below therefore see an
--       empty set of non-NULL values and must return 0.
-- Observed before the fix: the second call returned 1.

-- ---------------------------------------------------------------- as filed
DROP TABLE IF EXISTS t_c2;
CREATE TABLE t_c2 (c2 TINYTEXT);
INSERT INTO t_c2 (c2) VALUES ('');
SELECT AES_ENCRYPT(NULL, (SELECT t_c2.c2 FROM t_c2)) AS ref0,
       COUNT(DISTINCT 1, NULL) AS ref1,
       COUNT(DISTINCT 1, AES_ENCRYPT(NULL, (SELECT t_c2.c2 FROM t_c2))) AS ref2
FROM t_c2;
-- Expected: ref2 = 0.

-- ------------------------------------------------- the paper's Listing 3
CREATE TABLE t (c INT);
INSERT INTO t VALUES (1);
SELECT COUNT(DISTINCT
      AES_ENCRYPT(1, NULL)) v1;
SELECT COUNT(DISTINCT AES_ENCRYPT(
      NULL, (SELECT c FROM t))) v2;
-- Expected: 0, 0
-- Actual (before the fix): 0, 1
