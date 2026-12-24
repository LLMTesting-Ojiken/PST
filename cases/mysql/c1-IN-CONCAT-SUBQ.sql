-- c1  IN combined with CONCAT() and a scalar subquery gives a wrong result
-- Component: C6 (property: derived-table / subquery complication)  Expected: r1 = 0
DROP TABLE IF EXISTS t_c1;
CREATE TABLE t_c1 (c1 DECIMAL);
INSERT INTO t_c1 (c1) VALUES (1);
SELECT 1 IN ('-1', CONCAT(1.0, (SELECT t_c1.c1 FROM t_c1))) AS r1 FROM t_c1;
SELECT CONCAT(1.0, (SELECT t_c1.c1 FROM t_c1)) AS concat_only;
