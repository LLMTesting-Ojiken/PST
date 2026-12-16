CREATE DATABASE IF NOT EXISTS pst_crdb_bug;
USE pst_crdb_bug;
SET application_name = 'pst';
DROP TABLE IF EXISTS v0;
CREATE TABLE v0 (c0 INT PRIMARY KEY, c1 STRING);
INSERT INTO v0 VALUES (1,'a'),(2,'b');
SELECT 'c8a', MD5((SELECT v0.c1 FROM v0 WHERE v0.c0 = 1)) AS via_subquery;
SELECT 'c8b', MD5('a') AS constant;
