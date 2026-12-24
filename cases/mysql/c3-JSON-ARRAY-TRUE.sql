-- c3  JSON_ARRAY() gives a different JSON type for equivalent TRUE expressions (the table-referencing scalar subquery becomes the number 1)
-- Component: C6 (the same root cause is also reachable through the C5 NULL guard)  Expected: all three JSON_ARRAY() calls give [true]
DROP TABLE IF EXISTS t_c3;
CREATE TABLE t_c3 (c0 BLOB NULL);
INSERT INTO t_c3 (c0) VALUES (1);
SELECT (TRUE), (SELECT TRUE), (SELECT TRUE FROM t_c3),
       JSON_ARRAY(TRUE),
       JSON_ARRAY((SELECT TRUE)),
       JSON_ARRAY((SELECT TRUE FROM t_c3))
FROM t_c3;
