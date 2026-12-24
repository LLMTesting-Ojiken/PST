CREATE DATABASE IF NOT EXISTS pst_crdb_bug;
USE pst_crdb_bug;
SET application_name = 'pst';
DROP DATABASE IF EXISTS pst_hang CASCADE;
CREATE DATABASE pst_hang;
-- The original report needs a second session holding a schema lock before it
-- hangs, which one session cannot produce. What is left here is the DDL path,
-- kept only to mark the statement as syntactically reachable.
DROP DATABASE IF EXISTS pst_hang CASCADE;
