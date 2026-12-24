-- c4  the IN predicate returns TRUE although every equality against the list returns FALSE
-- Component: C6  Expected: re2 = 0
DROP TABLE IF EXISTS t_c4;
CREATE TABLE t_c4 (c0 MEDIUMTEXT);
INSERT INTO t_c4 (c0) VALUES ('1');
SELECT '' = TIMEDIFF((SELECT '1' WHERE (IFNULL(t_c4.c0, 251) >= 0)), 1) AS re0,
       '' = 'None' AS re1,
       ('' IN (TIMEDIFF((SELECT '1' WHERE (IFNULL(t_c4.c0, 251) >= 0)), 1), 'None')) AS re2
FROM t_c4;
