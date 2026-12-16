CREATE DATABASE IF NOT EXISTS pst_tidb_bug;
USE pst_tidb_bug;
SELECT 'c9', GREATEST('abc','abd') REGEXP 'ab', GREATEST(CAST('abc' AS CHAR), CAST('abd' AS CHAR)) REGEXP 'ab';
