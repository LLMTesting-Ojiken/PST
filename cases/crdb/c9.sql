CREATE DATABASE IF NOT EXISTS pst_crdb_bug;
USE pst_crdb_bug;
SET application_name = 'pst';
DROP TABLE IF EXISTS v0;
CREATE TABLE v0 (c0 INT PRIMARY KEY, c1 STRING);
INSERT INTO v0 VALUES (1,'a'),(2,'b');
SELECT 'c9', (SELECT v0.c1 FROM (VALUES (1),(2)) AS w(x) WHERE w.x = v0.c0 LIMIT 1) AS y FROM v0 ORDER BY v0.c0;
