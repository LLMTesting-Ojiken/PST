-- c6  IN() returns 1 instead of NULL when the list contains NULL and no element matches
-- Component: C5 (function-argument equivalence rules)  Expected: NULL on the second and third rows
DROP TABLE IF EXISTS t_c6;
SELECT 0 IN (NULL, '0.5') AS in_result;
SELECT (0 = NULL) OR (0 = '0.5') AS decomposed;
