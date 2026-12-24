-- c10  LAST_INSERT_ID(expr) differs when the argument is passed directly and when it is wrapped in COALESCE
-- Component: C5  Expected: the direct and the wrapped form agree (both 0, since the string does not convert to an integer)
DROP TABLE IF EXISTS t_c10;
CREATE TABLE t_c10 (c0 LONGTEXT);
INSERT INTO t_c10 (c0) VALUES ('\n69!q]');
SELECT t_c10.c0,
       COALESCE(t_c10.c0, t_c10.c0) AS co,
       LAST_INSERT_ID(t_c10.c0) AS direct,
       LAST_INSERT_ID(COALESCE(t_c10.c0, t_c10.c0)) AS wrapped
FROM t_c10;
