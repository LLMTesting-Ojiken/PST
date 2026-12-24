-- c5  NULLIF() differs between a NULL literal and a NULL-valued BIGINT
-- Component: C5  Expected: both column_case and literal_case give 'str24'
DROP TABLE IF EXISTS t_c5;
CREATE TABLE t_c5 (c0 BIGINT(28));
INSERT INTO t_c5 (c0) VALUES (NULL);
SELECT NULLIF('str24', t_c5.c0) AS column_case,
       NULLIF('str24', NULL)       AS literal_case
FROM t_c5;
