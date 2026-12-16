CREATE DATABASE IF NOT EXISTS pst_crdb_bug;
USE pst_crdb_bug;
SET application_name = 'pst';
DROP DATABASE IF EXISTS pst_hang CASCADE;
CREATE DATABASE pst_hang;
-- 原 issue 需要并发会话持有 schema lock 才会挂住，单会话跑不出来；这里只留 DDL 路径做语法可达性标记
DROP DATABASE IF EXISTS pst_hang CASCADE;
