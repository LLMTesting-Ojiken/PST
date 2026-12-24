-- c9  REPLACE() gives different results with and without GROUP BY
-- Component: C6  Expected: str476 from both queries
DROP TABLE IF EXISTS t_c9;
CREATE TABLE t_c9 (c0 SMALLINT, c1 DECIMAL);
INSERT INTO t_c9 (c0, c1) VALUES (NULL, 1);
SELECT REPLACE('str16', t_c9.c1, 47) AS ref2 FROM t_c9;
SELECT REPLACE('str16', t_c9.c1, 47) AS ref2 FROM t_c9 GROUP BY t_c9.c1;
