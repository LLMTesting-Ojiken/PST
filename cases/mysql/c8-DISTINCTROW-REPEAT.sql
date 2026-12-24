-- c8  DISTINCTROW makes REPEAT() with a scalar subquery repeat extra content
-- Component: C6  Expected: str4str4 from both queries
DROP TABLE IF EXISTS t_c8;
CREATE TABLE t_c8 (c0 DECIMAL NULL, c1 DECIMAL NULL);
INSERT INTO t_c8 (c0, c1) VALUES (NULL, NULL);
SELECT DISTINCTROW REPEAT((SELECT 'str4' FROM t_c8), 2) AS ref0 FROM t_c8;
SELECT REPEAT((SELECT 'str4' FROM t_c8), 2) AS ref0 FROM t_c8;
