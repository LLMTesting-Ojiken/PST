CREATE DATABASE IF NOT EXISTS pst_tidb_bug;
USE pst_tidb_bug;
SELECT 'c2a', LEAST('-1','-10','-2'), LEAST(TRUE,FALSE);
SELECT 'c2b', LEAST(1,2.5,'abc'), LEAST(1,2.5),(SELECT LEAST(1,2.5,'abc'));
