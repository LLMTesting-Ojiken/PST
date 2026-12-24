-- c7  a FLOAT ZEROFILL column behaves differently in UPPER() and CHARACTER_LENGTH()
-- Component: C5  Expected: r2 carries no zero padding, and ref3 and ref4 have the same length
DROP TABLE IF EXISTS t_c7;
CREATE TABLE t_c7 (c0 FLOAT ZEROFILL);
INSERT INTO t_c7 (c0) VALUES (0.4645);
SELECT t_c7.c0 AS r0, UPPER(0.4645) AS r1, UPPER(t_c7.c0) AS r2 FROM t_c7;
DROP TABLE IF EXISTS t_c7;
CREATE TABLE t_c7 (c0 FLOAT ZEROFILL);
INSERT INTO t_c7 (c0) VALUES (0);
SELECT t_c7.c0 AS ref0,
       (SELECT COALESCE(t_c7.c0, t_c7.c0)) AS ref1,
       (SELECT t_c7.c0) AS ref2,
       CHARACTER_LENGTH((SELECT COALESCE(t_c7.c0, t_c7.c0))) AS ref3,
       CHARACTER_LENGTH((SELECT t_c7.c0)) AS ref4
FROM t_c7;
